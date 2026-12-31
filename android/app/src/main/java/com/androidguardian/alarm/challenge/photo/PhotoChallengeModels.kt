package com.androidguardian.alarm.challenge.photo

import android.graphics.Bitmap

enum class VerifierStatus {
    READY,
    MODEL_MISSING,
    CONFIG_INVALID,
    LOAD_ERROR
}

enum class ThresholdProfile {
    BALANCED,
    HIGH_RECALL
}

data class PhotoChallengeItem(
    val key: String,
    val displayName: String,
    val hint: String,
    val preferFrontCamera: Boolean = false
)

object PhotoChallengeCatalog {
    val ALL_ITEMS: List<PhotoChallengeItem> = listOf(
        PhotoChallengeItem(
            key = "bible",
            displayName = "Bible",
            hint = "Frame the cover or open pages of your Bible inside the square."
        ),
        PhotoChallengeItem(
            key = "coffee_machine",
            displayName = "Coffee Machine",
            hint = "Capture your coffee machine clearly in good light."
        ),
        PhotoChallengeItem(
            key = "cross",
            displayName = "Cross",
            hint = "Center your wall or necklace cross inside the square guide."
        ),
        PhotoChallengeItem(
            key = "electric_kettle",
            displayName = "Electric Kettle",
            hint = "Take a clear shot of your electric kettle."
        ),
        PhotoChallengeItem(
            key = "golden_coin",
            displayName = "Golden Coin",
            hint = "Hold or place the golden coin close enough to fill the center."
        ),
        PhotoChallengeItem(
            key = "kettlebell",
            displayName = "Kettlebell",
            hint = "Frame the kettlebell handle and bell clearly."
        ),
        PhotoChallengeItem(
            key = "microwave",
            displayName = "Microwave",
            hint = "Step back enough to include the front door of the microwave."
        ),
        PhotoChallengeItem(
            key = "painting",
            displayName = "Painting (Wanderer above the Sea of Fog)",
            hint = "Frame the Wanderer above the Sea of Fog painting squarely."
        ),
        PhotoChallengeItem(
            key = "me_shirtless",
            displayName = "Me (Shirtless)",
            hint = "Use the front camera or mirror to verify you are out of bed.",
            preferFrontCamera = true
        ),
        PhotoChallengeItem(
            key = "soap_dispenser",
            displayName = "Soap Dispenser",
            hint = "Capture your bathroom/sink soap dispenser clearly."
        ),
        PhotoChallengeItem(
            key = "static_bicycle",
            displayName = "Stationary Exercise Bike",
            hint = "Step back so the stationary exercise bike is clearly visible."
        ),
        PhotoChallengeItem(
            key = "toothbrush",
            displayName = "Toothbrush",
            hint = "Hold or frame your toothbrush clearly inside the square guide."
        )
    )

    private val byKey: Map<String, PhotoChallengeItem> = ALL_ITEMS.associateBy { it.key }

    fun find(key: String): PhotoChallengeItem? = byKey[key.trim().lowercase()]

    fun labelFor(key: String): String = find(key)?.displayName ?: key.replace('_', ' ')
}

data class PhotoVerificationResult(
    val passed: Boolean,
    val itemKey: String,
    val score: Float,
    val threshold: Float,
    val positiveCosine: Float,
    val maxDistractorCosine: Float,
    val reason: String,
    val status: VerifierStatus
)

data class GoldenVectorSampleResult(
    val sampleId: String,
    val itemKey: String,
    val cosineToExpected: Float,
    val passed: Boolean,
    val score: Float,
    val verifiedMatch: Boolean,
    val error: String? = null,
    val balancedMatchesExpected: Boolean = true,
    val highRecallMatchesExpected: Boolean = true,
    val inferenceMs: Long = 0L
)

data class GoldenParityReport(
    val totalSamples: Int,
    val passedSamples: Int,
    val minCosineSimilarity: Float,
    val meanCosineSimilarity: Float,
    val allPassed: Boolean,
    val results: List<GoldenVectorSampleResult>
)

interface PhotoChallengeVerifier {
    fun status(): VerifierStatus
    fun statusDetail(): String
    fun availableItems(): List<PhotoChallengeItem>
    suspend fun verify(
        bitmap: Bitmap,
        itemKey: String,
        thresholdProfile: ThresholdProfile = ThresholdProfile.BALANCED
    ): PhotoVerificationResult

    suspend fun runGoldenVectorCheck(
        goldenJson: String,
        minCosineOverride: Float? = null,
        imageLoader: suspend (String) -> Bitmap?
    ): GoldenParityReport

    fun unload()
}
