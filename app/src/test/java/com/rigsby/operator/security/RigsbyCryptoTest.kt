package com.rigsby.operator.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

/** Vectors are shared with laptop/tests/test_crypto.py; both sides must agree byte for byte. */
class RigsbyCryptoTest {
    private val code = "7K2M-9QXR-4HTB"
    private val keyHex = "9cc49e00b6d5a9a2479daea44866dc0a0b1470a3bbe54b2b1b5428fcb7aa79cd"
    private val keyId = "2f6692f4"
    private val ctHex = "1ed0d0ca54b8f3da96f351d45ec464ca0c98df53f76c18319d44519889ad439abc81d45e6e6aa3dc9ace8c0825e655a44241194dacf13e0a87"
    private val plaintext = """{"request_id":"req_001","x":540,"y":1200}"""
    private val nonce = ByteArray(12) { it.toByte() }
    private val aad = RigsbyCrypto.requestAad("POST", "/input/tap", 1700000000000)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun derivesSameKeyAsLaptop() {
        val key = RigsbyCrypto.deriveKey(code)
        assertEquals(keyHex, hex(key))
        assertEquals(keyId, RigsbyCrypto.keyId(key))
    }

    @Test
    fun normalizesCodeVariants() {
        assertEquals(keyHex, hex(RigsbyCrypto.deriveKey("7k2m 9qxr 4htb")))
    }

    @Test
    fun sealsSameCiphertextAsLaptop() {
        val key = RigsbyCrypto.deriveKey(code)
        assertEquals(ctHex, hex(RigsbyCrypto.seal(key, nonce, plaintext.toByteArray(), aad)))
    }

    @Test
    fun opensLaptopCiphertext() {
        val key = RigsbyCrypto.deriveKey(code)
        val ct = ctHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(plaintext.toByteArray(), RigsbyCrypto.open(key, nonce, ct, aad))
    }

    @Test(expected = AEADBadTagException::class)
    fun rejectsWrongEndpoint() {
        val key = RigsbyCrypto.deriveKey(code)
        val ct = RigsbyCrypto.seal(key, nonce, plaintext.toByteArray(), aad)
        RigsbyCrypto.open(key, nonce, ct, RigsbyCrypto.requestAad("POST", "/input/swipe", 1700000000000))
    }

    @Test
    fun generatedCodesRoundTrip() {
        val generated = RigsbyCrypto.generatePairingCode()
        assertEquals(14, generated.length)
        RigsbyCrypto.deriveKey(generated)
    }

    @Test
    fun replayGuardRejectsRepeatsAndStaleRequests() {
        val guard = ReplayGuard(windowMs = 1_000)
        assertTrue(guard.accept("n1", 10_000, nowMs = 10_100))
        assertFalse(guard.accept("n1", 10_000, nowMs = 10_200))
        assertFalse(guard.accept("n2", 5_000, nowMs = 10_200))
    }

    // Connecting to the Rigsby server; vectors shared with laptop/tests/test_crypto.py.
    @Test
    fun connectProofsMatchServer() {
        val key = RigsbyCrypto.deriveKey(code)
        val challenge = RigsbyCrypto.b64(ByteArray(32) { it.toByte() })
        assertEquals("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=", challenge)
        assertEquals("roKmCNUPxluAK3DFB2z1zp626pwgK1y3ilZ9pyaNKFY=", RigsbyCrypto.helloProof(key, "phone", challenge))
        assertEquals("6UBIvPKPalLDfErDwHARyKTiBfi77ZLjthQ3iN27VWM=", RigsbyCrypto.welcomeProof(key, "phone", challenge))
        assertTrue(RigsbyCrypto.proofsEqual("abc", "abc"))
        assertFalse(RigsbyCrypto.proofsEqual("abc", "abd"))
    }
}
