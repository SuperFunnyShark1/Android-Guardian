package com.androidguardian.youtube

import android.content.Context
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
 * Android ML Kit CatGuard pipeline:
 * 1. LRU verdict cache (in-memory).
 * 2. ML Kit Language ID (replaces lingua).
 * 3. Italian ("it") allowlist bypass via Rust rules.
 * 4. Lazy Spanish->English ML Kit Translate (replaces ~1.14 GB Opus-MT).
 * 5. Rust Tier-1 rules + VideoClassifier stub (ONNX Runtime Mobile hook ready).
 */
class MlKitCatGuardPipeline(context: Context) {
    private val rulesToml: String = runCatching {
        context.assets.open("rules.toml").bufferedReader().use { it.readText() }
    }.getOrDefault("")

    private val languageIdentifier = LanguageIdentification.getClient()
    private val verdictCache = LruCache<String, CatGuardVerdictDto>(128)
    private var esToEnTranslator: Translator? = null

    suspend fun evaluate(meta: FetchedVideoMeta): CatGuardVerdictDto {
        verdictCache.get(meta.videoId)?.let { return it }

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

        val verdict = catguardClassifyVideo(
            rulesToml = rulesToml,
            videoId = meta.videoId,
            channelId = meta.channelId,
            title = meta.title,
            description = meta.description,
            detectedLanguage = detectedLang,
            translatedTitle = translatedTitle,
            translatedDescription = translatedDesc,
            decisionThreshold = 0.60f
        )
        verdictCache.put(meta.videoId, verdict)
        return verdict
    }

    private fun getOrCreateEsTranslator(): Translator {
        esToEnTranslator?.let { return it }
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.SPANISH)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build()
        return Translation.getClient(options).also { esToEnTranslator = it }
    }

    /** Release native ML Kit translator resources on idle or ComponentCallbacks2.onTrimMemory. */
    fun trimMemory() {
        esToEnTranslator?.close()
        esToEnTranslator = null
    }

    fun close() {
        trimMemory()
        languageIdentifier.close()
    }
}
