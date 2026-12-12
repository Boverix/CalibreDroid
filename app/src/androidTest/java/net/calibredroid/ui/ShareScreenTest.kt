package net.calibredroid.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.calibredroid.platform.ServerState
import net.calibredroid.server.ServerConfig
import net.calibredroid.ui.share.ShareScreen
import net.calibredroid.ui.theme.CalibredroidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun startsWithTheEnteredSettings() {
        var started: ServerConfig? = null
        compose.setContent {
            CalibredroidTheme { ShareScreen(state = ServerState(), initial = ServerConfig(), onBack = {}, onStart = { started = it }, onStop = {}) }
        }
        compose.onNodeWithText("Port").performTextReplacement("80") // below 1024: not allowed
        compose.onNodeWithText("Start sharing").assertIsNotEnabled()
        compose.onNodeWithText("Port").performTextReplacement("8181")
        compose.onNodeWithText("Start sharing").performScrollTo().assertIsEnabled().performClick()
        assertEquals(8181, started?.port)
    }

    @Test fun showsTheAddressesWhileSharing() {
        var stopped = false
        val state = ServerState(running = true, urls = listOf("http://192.168.1.20:8080/"))
        compose.setContent {
            CalibredroidTheme { ShareScreen(state = state, initial = ServerConfig(), onBack = {}, onStart = {}, onStop = { stopped = true }) }
        }
        compose.onNodeWithText("http://192.168.1.20:8080/").assertExists()
        compose.onNodeWithText("http://192.168.1.20:8080/opds").assertExists()
        compose.onNodeWithText("Stop sharing").performScrollTo().performClick()
        assertEquals(true, stopped)
    }
}
