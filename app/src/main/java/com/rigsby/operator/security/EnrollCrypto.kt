package com.rigsby.operator.security

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signing in with an emailed code: the device side of rigsby_core/enroll.py, byte for byte.
 *
 * K = HKDF-SHA256(ECDH-P256(device, server), salt = SHA256("rigsby-v1 enroll\ncode\n" + code),
 *                 info = "rigsby-v1 enroll\nkey\n" + email + "\n" + b64(device_pub) + "\n" + b64(server_pub))
 * The code and K never cross the wire; only HMAC(K, "…confirm\ndevice") and "…server" do.
 * Pure JVM, so the vectors shared with core/tests/test_enroll.py run as unit tests.
 */
object EnrollCrypto {
    private const val LABEL = "rigsby-v1 enroll"
    private const val CODE_DIGITS = 6
    private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    val params: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }

    /** For tests: the key pair with this private scalar. */
    fun keyPairFromScalar(scalar: BigInteger): Pair<PrivateKey, ByteArray> {
        val private = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(scalar, params))
        val point = multiplyGenerator(scalar)
        return private to encodePoint(point)
    }

    /** Uncompressed SEC1 encoding (65 bytes), as Python's X962 UncompressedPoint. */
    fun publicBytes(pair: KeyPair): ByteArray = encodePoint((pair.public as ECPublicKey).w)

    fun normalizeEmail(email: String): String {
        val e = email.trim().lowercase()
        require(e.length <= 254 && EMAIL.matches(e)) { "That doesn't look like an email address." }
        return e
    }

    fun normalizeCode(code: String): String {
        val digits = code.filter { it.isDigit() }
        require(digits.length == CODE_DIGITS) { "The code has $CODE_DIGITS digits." }
        return digits
    }

    fun deriveKey(
        private: PrivateKey, peerPub: ByteArray, email: String, code: String,
        devicePub: ByteArray, serverPub: ByteArray,
    ): ByteArray {
        val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(decodePoint(peerPub), params))
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(private)
            doPhase(peer, true)
            generateSecret()
        }
        val salt = MessageDigest.getInstance("SHA-256").digest("$LABEL\ncode\n${normalizeCode(code)}".toByteArray())
        val info = listOf(LABEL, "key", normalizeEmail(email), RigsbyCrypto.b64(devicePub), RigsbyCrypto.b64(serverPub))
            .joinToString("\n").toByteArray()
        return hkdf(shared, salt, info)
    }

    fun confirm(key: ByteArray, side: String): String =
        RigsbyCrypto.b64(hmac(key, "$LABEL\nconfirm\n$side".toByteArray()))

    /** HKDF-SHA256 (RFC 5869) for one 32-byte block. */
    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val prk = hmac(salt, ikm)
        return hmac(prk, info + byteArrayOf(1))
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private fun encodePoint(p: ECPoint): ByteArray = byteArrayOf(4) + fixed(p.affineX) + fixed(p.affineY)

    private fun decodePoint(bytes: ByteArray): ECPoint {
        require(bytes.size == 65 && bytes[0] == 4.toByte()) { "malformed public key" }
        return ECPoint(BigInteger(1, bytes.copyOfRange(1, 33)), BigInteger(1, bytes.copyOfRange(33, 65)))
    }

    private fun fixed(n: BigInteger): ByteArray {
        val raw = n.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
        return ByteArray(32 - raw.size) + raw
    }

    // Plain double-and-add over P-256, only for deriving test public keys from fixed scalars.
    private fun multiplyGenerator(k: BigInteger): ECPoint {
        val field = params.curve.field as java.security.spec.ECFieldFp
        val p = field.p
        val a = params.curve.a
        var result: ECPoint = ECPoint.POINT_INFINITY
        var addend = params.generator
        for (i in 0 until k.bitLength()) {
            if (k.testBit(i)) result = add(result, addend, p, a)
            addend = add(addend, addend, p, a)
        }
        return result
    }

    private fun add(u: ECPoint, v: ECPoint, p: BigInteger, a: BigInteger): ECPoint {
        if (u == ECPoint.POINT_INFINITY) return v
        if (v == ECPoint.POINT_INFINITY) return u
        val lambda = if (u == v) {
            u.affineX.pow(2).multiply(BigInteger.valueOf(3)).add(a)
                .multiply(u.affineY.shiftLeft(1).modInverse(p)).mod(p)
        } else {
            if (u.affineX == v.affineX) return ECPoint.POINT_INFINITY
            v.affineY.subtract(u.affineY).multiply(v.affineX.subtract(u.affineX).modInverse(p)).mod(p)
        }
        val x = lambda.pow(2).subtract(u.affineX).subtract(v.affineX).mod(p)
        val y = lambda.multiply(u.affineX.subtract(x)).subtract(u.affineY).mod(p)
        return ECPoint(x, y)
    }
}
