package com.androidguardian.challenge

import uniffi.guardian_bridge.hmacSignHex
import uniffi.guardian_bridge.hmacVerify

/**
 * Pluggable external proof verification boundary for NFC tags and QR unlock tokens.
 */
sealed interface ExternalProof {
    data class NfcTagProof(val tagUidHex: String, val payload: String) : ExternalProof
    data class QrPayloadProof(val rawPayload: String) : ExternalProof
}

data class ProofVerificationResult(
    val accepted: Boolean,
    val source: String,
    val reason: String
)

interface ExternalProofVerifier {
    fun verify(proof: ExternalProof): ProofVerificationResult
}

/**
 * Stub HMAC-backed verifier expecting payloads in the format:
 *   guardian-proof:v1:<nonce>:<hmac_hex>
 *
 * Uses pure-Kotlin HMAC hook by default so JVM unit tests work without loading native `.so`,
 * while production Android wires UniFFI `hmacSignHex` / `hmacVerify`.
 */
class HmacStubExternalProofVerifier(
    private val keyHex: String,
    private val signFn: (keyHex: String, payload: String) -> String = { k, p -> hmacSignHex(k, p) },
    private val verifyFn: (keyHex: String, payload: String, tagHex: String) -> Boolean = { k, p, t -> hmacVerify(k, p, t) }
) : ExternalProofVerifier {

    override fun verify(proof: ExternalProof): ProofVerificationResult {
        val (source, rawPayload) = when (proof) {
            is ExternalProof.NfcTagProof -> "nfc:${proof.tagUidHex.ifBlank { "unknown" }}" to proof.payload
            is ExternalProof.QrPayloadProof -> "qr" to proof.rawPayload
        }

        val parts = rawPayload.trim().split(":")
        if (parts.size != 4 || parts[0] != PREFIX || parts[1] != VERSION) {
            return ProofVerificationResult(
                accepted = false,
                source = source,
                reason = "Invalid proof format (expected $PREFIX:$VERSION:<nonce>:<hmac>)."
            )
        }
        val nonce = parts[2]
        val providedTag = parts[3]
        if (nonce.length < 4 || providedTag.isBlank()) {
            return ProofVerificationResult(
                accepted = false,
                source = source,
                reason = "Proof nonce or signature is missing."
            )
        }

        val body = "$PREFIX:$VERSION:$nonce"
        val valid = runCatching { verifyFn(keyHex, body, providedTag) }.getOrDefault(false)
        return if (valid) {
            ProofVerificationResult(
                accepted = true,
                source = source,
                reason = "Stub external proof accepted ($source)."
            )
        } else {
            ProofVerificationResult(
                accepted = false,
                source = source,
                reason = "HMAC signature verification failed."
            )
        }
    }

    fun issueTestProof(nonce: String): String {
        val body = "$PREFIX:$VERSION:$nonce"
        val tag = signFn(keyHex, body)
        return "$body:$tag"
    }

    companion object {
        const val PREFIX = "guardian-proof"
        const val VERSION = "v1"
    }
}
