package com.rigsby.operator.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wire-level cryptography shared with the Rigsby server (laptop/rigsby/client/crypto.py).
 *
 * Pairing: the phone shows a random 12-character code, entered on the Rigsby server. Both derive the same
 * 256-bit key from it with PBKDF2-HMAC-SHA256. Every request and response is then
 * sealed with AES-256-GCM, with associated data binding it to the endpoint, timestamp
 * and (for responses) the request that produced it.
 *
 * Pure JVM: no Android APIs, so it is covered by plain unit tests.
 */
object RigsbyCrypto {
    const val PROTOCOL = "rigsby-v1"
    const val KDF_ITERATIONS = 200_000
    const val NONCE_LEN = 12
    const val CODE_LEN = 12
    private const val TAG_BITS = 128
    private val KDF_SALT = "rigsby-pairing-v1".toByteArray(Charsets.UTF_8)

    /** Crockford base32: no I, L, O, U, so codes are hard to misread. */
    const val CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    private val random = SecureRandom()

    fun generatePairingCode(): String {
        val chars = CharArray(CODE_LEN) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }
        return String(chars).chunked(4).joinToString("-")
    }

    /** Uppercases, strips separators and maps commonly confused letters. */
    fun normalizeCode(code: String): String =
        code.uppercase()
            .filter { it.isLetterOrDigit() }
            .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
            .joinToString("")

    fun deriveKey(code: String): ByteArray {
        val normalized = normalizeCode(code)
        require(normalized.length == CODE_LEN && normalized.all { it in CODE_ALPHABET }) {
            "Pairing code must be $CODE_LEN characters"
        }
        val spec = PBEKeySpec(normalized.toCharArray(), KDF_SALT, KDF_ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    /** Short fingerprint shown on both devices so the user can confirm they match. */
    fun keyId(key: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(key).take(4).joinToString("") { "%02x".format(it) }

    fun newNonce(): ByteArray = ByteArray(NONCE_LEN).also { random.nextBytes(it) }

    /** Returns ciphertext || 16-byte tag. */
    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    /** Throws javax.crypto.AEADBadTagException if the data was tampered with or the key is wrong. */
    fun open(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun requestAad(method: String, path: String, timestampMs: Long): ByteArray =
        "$PROTOCOL\nREQ\n$method\n$path\n$timestampMs".toByteArray(Charsets.UTF_8)

    fun responseAad(requestNonceB64: String): ByteArray =
        "$PROTOCOL\nRES\n$requestNonceB64".toByteArray(Charsets.UTF_8)

    fun binaryResponseAad(requestNonceB64: String): ByteArray =
        "$PROTOCOL\nRESBIN\n$requestNonceB64".toByteArray(Charsets.UTF_8)

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun unb64(text: String): ByteArray = Base64.getDecoder().decode(text)

    // Connecting to the Rigsby server (laptop/rigsby/handshake.py): the phone answers the server's
    // random challenge with an HMAC under the pairing key, and checks the server's answer the same way.

    fun helloProof(key: ByteArray, role: String, challengeB64: String): String =
        b64(hmacSha256(key, "$PROTOCOL\nHELLO\n$role\n$challengeB64"))

    fun welcomeProof(key: ByteArray, role: String, challengeB64: String): String =
        b64(hmacSha256(key, "$PROTOCOL\nWELCOME\n$role\n$challengeB64"))

    fun proofsEqual(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun hmacSha256(key: ByteArray, text: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(text.toByteArray(Charsets.UTF_8))
        }
}

/** Rejects stale timestamps and repeated nonces so captured requests cannot be replayed. */
class ReplayGuard(private val windowMs: Long = 120_000) {
    private val seen = LinkedHashMap<String, Long>()

    @Synchronized
    fun accept(nonceB64: String, timestampMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (kotlin.math.abs(nowMs - timestampMs) > windowMs) return false
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            if (nowMs - iterator.next().value > 2 * windowMs) iterator.remove() else break
        }
        if (seen.containsKey(nonceB64)) return false
        seen[nonceB64] = nowMs
        return true
    }
}
