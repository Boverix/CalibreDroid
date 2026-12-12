package net.calibredroid.platform

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class KeystoreCipherTest {
    private val alias = "calibredroid-test-key"
    private val cipher = KeystoreCipher(alias)

    @After fun deleteKey() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }

    @Test fun encryptsAndDecrypts() {
        val plain = "pässwörd".toByteArray()
        val a = cipher.encrypt(plain)
        val b = cipher.encrypt(plain)
        assertFalse(a.contentEquals(b)) // a fresh IV each time
        assertArrayEquals(plain, cipher.decrypt(a))
        assertArrayEquals(plain, KeystoreCipher(alias).decrypt(b)) // the key stays in the Keystore
    }

    @Test fun rejectsChangedOrForeignData() {
        val sealed = cipher.encrypt("secret".toByteArray())
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertThrows(Exception::class.java) { cipher.decrypt(sealed) }
        assertThrows(Exception::class.java) { cipher.decrypt(ByteArray(5)) }
    }
}
