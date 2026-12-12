package net.calibredroid.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.calibredroid.platform.KeystoreCipher
import net.calibredroid.platform.ShareSettingsStore
import net.calibredroid.server.ServerConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/** The saved passwords are encrypted with the Keystore, and plain ones from older versions are migrated. */
@RunWith(AndroidJUnit4::class)
class PasswordStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val alias = "calibredroid-test-settings"
    private val cipher = KeystoreCipher(alias)
    private val serverPrefs get() = context.getSharedPreferences(SettingsStore.FILE_NAME, Context.MODE_PRIVATE)
    private val sharePrefs get() = context.getSharedPreferences(ShareSettingsStore.FILE_NAME, Context.MODE_PRIVATE)
    private var savedServer: Map<String, *> = emptyMap<String, Any>()
    private var savedShare: Map<String, *> = emptyMap<String, Any>()

    // These are the app's own settings files: keep and restore what the app had saved.
    @Before fun keep() {
        savedServer = serverPrefs.all
        savedShare = sharePrefs.all
        serverPrefs.edit().clear().commit()
        sharePrefs.edit().clear().commit()
    }

    @After fun restore() {
        serverPrefs.edit().clear().apply { savedServer.forEach { (k, v) -> if (v is String) putString(k, v) else if (v is Int) putInt(k, v) else if (v is Boolean) putBoolean(k, v) } }.commit()
        sharePrefs.edit().clear().apply { savedShare.forEach { (k, v) -> if (v is String) putString(k, v) else if (v is Int) putInt(k, v) else if (v is Boolean) putBoolean(k, v) } }.commit()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }

    @Test fun serverPasswordIsEncrypted() {
        SettingsStore(context, cipher).update { it.copy(url = "http://nas:8080", username = "me", password = "hunter2") }
        val raw = serverPrefs.getString("password", null)!!
        assertTrue(raw.startsWith(StoredSecret.PREFIX))
        assertFalse(raw.contains("hunter2"))
        assertEquals("hunter2", SettingsStore(context, cipher).settings.value.password)
    }

    @Test fun plainServerPasswordIsMigrated() {
        serverPrefs.edit().putString("password", "old-plain").commit()
        assertEquals("old-plain", SettingsStore(context, cipher).settings.value.password)
        Thread.sleep(200) // the re-save is applied asynchronously
        assertTrue(serverPrefs.getString("password", null)!!.startsWith(StoredSecret.PREFIX))
        assertEquals("old-plain", SettingsStore(context, cipher).settings.value.password)
    }

    @Test fun sharePasswordIsEncryptedAndMigrated() {
        val store = ShareSettingsStore(context, cipher)
        store.save(ServerConfig(port = 8090, username = "u", password = "s3cret", https = true))
        assertFalse(sharePrefs.getString("password", null)!!.contains("s3cret"))
        assertEquals(ServerConfig(port = 8090, username = "u", password = "s3cret", https = true), store.load())

        sharePrefs.edit().putString("password", "legacy").commit()
        assertEquals("legacy", store.load().password)
        Thread.sleep(200)
        assertTrue(sharePrefs.getString("password", null)!!.startsWith(StoredSecret.PREFIX))
    }
}
