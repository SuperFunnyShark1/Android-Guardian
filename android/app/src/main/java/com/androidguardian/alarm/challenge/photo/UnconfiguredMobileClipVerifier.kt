package com.androidguardian.alarm.challenge.photo

import android.graphics.Bitmap

/**
 * Clean fallback verifier used when MobileCLIP2-S2 ONNX assets are not installed yet.
 * Returns MODEL_MISSING cleanly with zero crashes and never silently auto-passes.
 */
class UnconfiguredMobileClipVerifier(
    private val detail: String = "MobileCLIP2-S2 model not installed yet — drop files into assets/mobileclip2/"
) : PhotoChallengeVerifier {

    override fun status(): VerifierStatus = VerifierStatus.MODEL_MISSING

    override fun statusDetail(): String = detail

    override fun availableItems(): List<PhotoChallengeItem> = PhotoChallengeCatalog.ALL_ITEMS

    override suspend fun verify(
        bitmap: Bitmap,
        itemKey: String,
        thresholdProfile: ThresholdProfile
    ): PhotoVerificationResult = PhotoVerificationResult(
        passed = false,
        itemKey = itemKey,
        score = 0f,
        threshold = 1f,
        positiveCosine = 0f,
        maxDistractorCosine = 0f,
        reason = detail,
        status = VerifierStatus.MODEL_MISSING
    )

    override suspend fun runGoldenVectorCheck(
        goldenJson: String,
        minCosineOverride: Float?,
        imageLoader: suspend (String) -> Bitmap?
    ): GoldenParityReport = GoldenParityReport(
        totalSamples = 0,
        passedSamples = 0,
        minCosineSimilarity = 0f,
        meanCosineSimilarity = 0f,
        allPassed = false,
        results = emptyList()
    )

    override fun unload() = Unit
}
