package com.androidguardian.youtube

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await
import uniffi.guardian_bridge.CatGuardVerdictDto
import uniffi.guardian_bridge.catguardClassifyVideo

/**
 * Android ML Kit + ONNX Runtime Mobile CatGuard pipeline:
 * 1. In-memory LRU cache -> persistent 7-day SQLite cache.
 * 2. Lazy ML Kit Language ID (replaces lingua).
 * 3. Italian ("it") allowlist bypass via Rust rules.
 * 4. Lazy Spanish->English ML Kit Translate (replaces ~1.14 GB Opus-MT).
 * 5. Rust Tier-1 rules (whitelist / blacklist / allowed language / hard allowlist short-circuit).
 * 6. Lazy ONNX Runtime Mobile inference (`text_encoder.onnx` + `thumbnail_cnn.onnx`), fail-safe ALLOW.
 */
class MlKitCatGuardPipeline(context: Context) {
    private val rulesToml: String = runCatching {
        context.assets.open("rules.toml").bufferedReader().use { it.readText() }
    }.getOrDefault("")

    @Volatile
    private var languageIdentifierInitialized = false

    private val languageIdentifier: LanguageIdentifier by lazy {
        languageIdentifierInitialized = true
        LanguageIdentification.getClient()
    }

    private val memoryCache = LruCache<String, CatGuardVerdictDto>(128)
    private val sqliteCache = CatGuardVerdictCache(context.applicationContext)
    private val onnxClassifier = OnnxCatGuardClassifier(context.applicationContext)
    private var esToEnTranslator: Translator? = null

    fun getCachedVerdict(videoId: String): CatGuardVerdictDto? {
        memoryCache.get(videoId)?.let { return it }
        sqliteCache.get(videoId)?.let { cached ->
            memoryCache.put(videoId, cached)
            return cached
        }
        return null
    }

    suspend fun evaluate(
        meta: FetchedVideoMeta,
        thumbnail: Bitmap? = null
    ): CatGuardVerdictDto = evaluateInternal(
        meta = meta,
        providedThumbnail = thumbnail,
        fetchThumbnail = null
    )

    /**
     * Evaluates a video while deferring thumbnail download/decoding until AFTER cache lookup
     * and Rust Tier-1 allowlist/language short-circuits. Any fetched Bitmap is owned and recycled
     * by this method once inference completes.
     */
    suspend fun evaluateWithLazyThumbnail(
        meta: FetchedVideoMeta,
        fetchThumbnail: suspend () -> Bitmap?
    ): CatGuardVerdictDto = evaluateInternal(
        meta = meta,
        providedThumbnail = null,
        fetchThumbnail = fetchThumbnail
    )

    private suspend fun evaluateInternal(
        meta: FetchedVideoMeta,
        providedThumbnail: Bitmap?,
        fetchThumbnail: (suspend () -> Bitmap?)?
    ): CatGuardVerdictDto {
        getCachedVerdict(meta.videoId)?.let { return it }

        val detectedLang = runCatching {
            val code = languageIdentifier.identifyLanguage(meta.title).await()
            if (code == "und") null else code
        }.getOrNull()

        var translatedTitle: String? = null
        var translatedDesc: String? = null

        if (detectedLang == "es") {
            val translator = getOrCreateEsTranslator()
            runCatching {
                translator.downloadModelIfNeeded().await()
                translatedTitle = translator.translate(meta.title).await()
                if (meta.description.isNotBlank()) {
                    translatedDesc = translator.translate(meta.description.take(400)).await()
                }
            }
        }

        val tier1Verdict = catguardClassifyVideo(
            rulesToml = rulesToml,
            videoId = meta.videoId,
            channelId = meta.channelId,
            title = meta.title,
            description = meta.description,
            detectedLanguage = detectedLang,
            translatedTitle = translatedTitle,
            translatedDescription = translatedDesc,
            decisionThreshold = OnnxCatGuardClassifier.DEFAULT_DECISION_THRESHOLD
        )

        // Short-circuit before fetching thumbnail or loading ONNX if Tier-1 rule or language allowlist matched.
        val finalVerdict = if (tier1Verdict.matchedRule != null ||
            tier1Verdict.reason.contains("UserWhitelist") ||
            tier1Verdict.reason.contains("UserBlacklist") ||
            tier1Verdict.reason.contains("AllowedLanguage") ||
            tier1Verdict.reason.contains("HardAllowlist")
        ) {
            tier1Verdict
        } else {
            val effectiveTitle = translatedTitle?.takeIf { it.isNotBlank() } ?: meta.title
            val effectiveDesc = translatedDesc?.takeIf { it.isNotBlank() } ?: meta.description
            val lazyThumb = if (providedThumbnail == null && fetchThumbnail != null) {
                runCatching { fetchThumbnail() }.getOrNull()
            } else {
                null
            }
            val effectiveThumb = providedThumbnail ?: lazyThumb
            val onnxResult = try {
                onnxClassifier.classify(
                    title = effectiveTitle,
                    description = effectiveDesc,
                    thumbnail = effectiveThumb,
                    decisionThreshold = OnnxCatGuardClassifier.DEFAULT_DECISION_THRESHOLD
                )
            } finally {
                if (lazyThumb != null) {
                    runCatching { lazyThumb.recycle() }
                }
            }
            CatGuardVerdictDto(
                block = onnxResult.block,
                score = onnxResult.probability,
                reason = onnxResult.reason,
                matchedRule = null,
                detectedLanguage = detectedLang,
                wasTranslated = translatedTitle != null
            )
        }

        memoryCache.put(meta.videoId, finalVerdict)
        sqliteCache.put(meta.videoId, finalVerdict)
        return finalVerdict
    }

    private fun getOrCreateEsTranslator(): Translator {
        esToEnTranslator?.let { return it }
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.SPANISH)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build()
        return Translation.getClient(options).also { esToEnTranslator = it }
    }

    /** Release native ML Kit translator & ONNX Runtime sessions on idle or ComponentCallbacks2.onTrimMemory. */
    fun trimMemory() {
        esToEnTranslator?.close()
        esToEnTranslator = null
        onnxClassifier.unload()
        memoryCache.evictAll()
    }

    fun close() {
        trimMemory()
        if (languageIdentifierInitialized) {
            languageIdentifier.close()
        }
        sqliteCache.close()
    }
}
