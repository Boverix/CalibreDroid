package net.calibredroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The same AES-GCM layout as the app's Keystore cipher, with an in-memory key. */
private class MemoryCipher(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return iv + c.doFinal(plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12)) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }
}

class StoredSecretTest {
    private val cipher = MemoryCipher()

    @Test fun roundTripHidesThePassword() {
        val sealed = StoredSecret.seal("pässwörd 🔑", cipher)
        assertTrue(sealed.startsWith(StoredSecret.PREFIX))
        assertFalse(sealed.contains("pässwörd"))
        assertNotEquals(sealed, StoredSecret.seal("pässwörd 🔑", cipher)) // fresh IV each time
        assertEquals(StoredSecret.Opened("pässwörd 🔑", needsResave = false), StoredSecret.open(sealed, cipher))
    }

    @Test fun emptyStaysEmpty() {
        assertEquals("", StoredSecret.seal("", cipher))
        assertEquals(StoredSecret.Opened("", false), StoredSecret.open("", cipher))
        assertEquals(StoredSecret.Opened("", false), StoredSecret.open(null, cipher))
    }

    @Test fun plainTextFromOlderVersionsIsReadAndMarkedForResave() {
        assertEquals(StoredSecret.Opened("secret", needsResave = true), StoredSecret.open("secret", cipher))
    }

    @Test fun undecryptableValuesReadAsEmpty() {
        val sealed = StoredSecret.seal("secret", cipher)
        // Another key (e.g. data restored on another phone), a changed byte, broken Base64.
        assertEquals(StoredSecret.Opened("", false), StoredSecret.open(sealed, MemoryCipher()))
        val tampered = sealed.dropLast(2) + (if (sealed.last() == 'A') "BA" else "AA")
        assertEquals("", StoredSecret.open(tampered, cipher).value)
        assertEquals("", StoredSecret.open(StoredSecret.PREFIX + "%%%", cipher).value)
    }
}
