package com.androidguardian.youtube

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import com.google.mlkit.nl.languageid.LanguageIdentification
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
 * 2. ML Kit Language ID (replaces lingua).
 * 3. Italian ("it") allowlist bypass via Rust rules.
 * 4. Lazy Spanish->English ML Kit Translate (replaces ~1.14 GB Opus-MT).
 * 5. Rust Tier-1 rules (whitelist / blacklist / allowed language / hard allowlist short-circuit).
 * 6. Lazy ONNX Runtime Mobile inference (`text_encoder.onnx` + `thumbnail_cnn.onnx`), fail-safe ALLOW.
 */
class MlKitCatGuardPipeline(context: Context) {
    private val rulesToml: String = runCatching {
        context.assets.open("rules.toml").bufferedReader().use { it.readText() }
    }.getOrDefault("")

    private val languageIdentifier = LanguageIdentification.getClient()
    private val memoryCache = LruCache<String, CatGuardVerdictDto>(128)
    private val sqliteCache = CatGuardVerdictCache(context.applicationContext)
    private val onnxClassifier = OnnxCatGuardClassifier(context.applicationContext)
    private var esToEnTranslator: Translator? = null

    suspend fun evaluate(
        meta: FetchedVideoMeta,
        thumbnail: Bitmap? = null
    ): CatGuardVerdictDto {
        memoryCache.get(meta.videoId)?.let { return it }
        sqliteCache.get(meta.videoId)?.let { cached ->
            memoryCache.put(meta.videoId, cached)
            return cached
        }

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

        // Short-circuit before loading ONNX if Tier-1 rule or language allowlist matched.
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
            val onnxResult = onnxClassifier.classify(
                title = effectiveTitle,
                description = effectiveDesc,
                thumbnail = thumbnail,
                decisionThreshold = OnnxCatGuardClassifier.DEFAULT_DECISION_THRESHOLD
            )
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
        languageIdentifier.close()
        sqliteCache.close()
    }
}
