package com.androidguardian

import com.androidguardian.challenge.ExternalProof
import com.androidguardian.challenge.HmacStubExternalProofVerifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalProofVerifierTest {

    private fun fakeSign(key: String, payload: String): String =
        Integer.toHexString((key + "|" + payload).hashCode())

    private fun fakeVerify(key: String, payload: String, tag: String): Boolean =
        fakeSign(key, payload) == tag

    @Test
    fun acceptsValidNfcAndQrProofAndRejectsTamperedOrMalformed() {
        val verifier = HmacStubExternalProofVerifier(
            keyHex = "deadbeef",
            signFn = ::fakeSign,
            verifyFn = ::fakeVerify
        )

        val valid = verifier.issueTestProof("nonce1234")
        assertTrue(verifier.verify(ExternalProof.QrPayloadProof(valid)).accepted)
        assertTrue(verifier.verify(ExternalProof.NfcTagProof("04AABBCC", valid)).accepted)

        assertFalse(verifier.verify(ExternalProof.QrPayloadProof("bad-format")).accepted)
        assertFalse(verifier.verify(ExternalProof.QrPayloadProof(valid + "0")).accepted)
        assertFalse(verifier.verify(ExternalProof.QrPayloadProof("guardian-proof:v1:a:tag")).accepted)
    }
}
