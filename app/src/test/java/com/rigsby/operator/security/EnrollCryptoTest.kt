package com.rigsby.operator.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

/** Vectors shared with core/tests/test_enroll.py: both sides must derive the same key and proofs. */
class EnrollCryptoTest {
    private val deviceScalar = BigInteger("1111111111111111111111111111111111111111111111111111111111111111", 16)
    private val serverScalar = BigInteger("2222222222222222222222222222222222222222222222222222222222222222", 16)
    private val devicePubB64 = "BAIX5hfwtkQ5KCePlpmeaaI6TywVK99tbN9m5bgCgtTtGUp968uXcS0t2jyoWqh2Wlb0X8dYWZZS8ol8ZTBuV5Q="
    private val serverPubB64 = "BNZak5d8qj0bCBhS/1ennkZfFmBXcwS66tUF3TpIWJzzUBheiVNy32Ih6joTdVfkc/3bZ1XwW9UHw8Uz/OnJEoU="
    private val keyB64 = "h9FIjGV0GRm00LDbUvLGYBc63iDTU4vkNAdtNqY2eDU="

    @Test
    fun sharedVectors() {
        val (devicePrivate, devicePub) = EnrollCrypto.keyPairFromScalar(deviceScalar)
        val (serverPrivate, serverPub) = EnrollCrypto.keyPairFromScalar(serverScalar)
        assertEquals(devicePubB64, RigsbyCrypto.b64(devicePub))
        assertEquals(serverPubB64, RigsbyCrypto.b64(serverPub))
        val fromDevice = EnrollCrypto.deriveKey(devicePrivate, serverPub, "You@Example.com ", "123 456", devicePub, serverPub)
        val fromServer = EnrollCrypto.deriveKey(serverPrivate, devicePub, "you@example.com", "123456", devicePub, serverPub)
        assertEquals(keyB64, RigsbyCrypto.b64(fromDevice))
        assertEquals(keyB64, RigsbyCrypto.b64(fromServer))
        assertEquals("rHuTTq/UVb4OIQS/RZdkwA5syG5NhCIkQVo3Fhu+Oas=", EnrollCrypto.confirm(fromDevice, "device"))
        assertEquals("5x0Lg72FjeoOuHfpx6u3YXm7o+4ur/DYJl2k4f5uIH8=", EnrollCrypto.confirm(fromDevice, "server"))
    }

    @Test
    fun aWrongCodeGivesAnotherKey() {
        val (devicePrivate, devicePub) = EnrollCrypto.keyPairFromScalar(deviceScalar)
        val (_, serverPub) = EnrollCrypto.keyPairFromScalar(serverScalar)
        val wrong = EnrollCrypto.deriveKey(devicePrivate, serverPub, "you@example.com", "123457", devicePub, serverPub)
        assertNotEquals(keyB64, RigsbyCrypto.b64(wrong))
    }

    @Test
    fun freshKeyPairsAgree() {
        val a = EnrollCrypto.newKeyPair()
        val b = EnrollCrypto.newKeyPair()
        val pa = EnrollCrypto.publicBytes(a)
        val pb = EnrollCrypto.publicBytes(b)
        assertEquals(65, pa.size)
        val k1 = EnrollCrypto.deriveKey(a.private, pb, "a@b.co", "000001", pa, pb)
        val k2 = EnrollCrypto.deriveKey(b.private, pa, "a@b.co", "000001", pa, pb)
        assertEquals(RigsbyCrypto.b64(k1), RigsbyCrypto.b64(k2))
    }

    @Test
    fun inputsAreChecked() {
        assertEquals("you@example.com", EnrollCrypto.normalizeEmail(" You@Example.COM "))
        assertThrows(IllegalArgumentException::class.java) { EnrollCrypto.normalizeEmail("nope") }
        assertThrows(IllegalArgumentException::class.java) { EnrollCrypto.normalizeCode("12345") }
    }
}
