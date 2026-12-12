package net.calibredroid.ui.settings

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.calibredroid.network.CertificatePins
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.calibredroid.AppContainer
import net.calibredroid.data.LibrarySource
import net.calibredroid.network.CalibreUrls

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    canGoBack: Boolean,
    onBack: () -> Unit,
    onSaved: () -> Unit,
) {
    // The form starts from the saved settings; later changes come from this form itself.
    val current by container.settingsStore.settings.collectAsStateWithLifecycle()
    var url by rememberSaveable { mutableStateOf(current.url) }
    var username by rememberSaveable { mutableStateOf(current.username) }
    var password by rememberSaveable { mutableStateOf(current.password) }
    var testing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    /** A self-signed certificate the user may choose to trust: (fingerprint, server). */
    var untrusted by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()

    fun connect(pin: String?) {
        if (CalibreUrls.normalizeBaseUrl(url) == null) {
            message = "That is not a valid address"
            return
        }
        testing = true
        message = null
        val previous = container.settingsStore.settings.value
        val address = url.trim()
        container.settingsStore.update {
            it.copy(
                source = LibrarySource.REMOTE, url = address, username = username.trim(), password = password,
                libraryId = if (it.url == address) it.libraryId else null,
                certificatePin = pin ?: if (it.url == address) it.certificatePin else "",
            )
        }
        scope.launch {
            try {
                val info = container.repository()?.libraryInfo() ?: error("Invalid address")
                testing = false
                if (info.libraryMap.isEmpty()) {
                    message = "Connected, but the server shares no libraries"
                } else {
                    onSaved()
                }
            } catch (e: Exception) {
                container.settingsStore.update { previous }
                val base = CalibreUrls.normalizeBaseUrl(address)
                if (CertificatePins.isTlsFailure(e) && base != null && base.isHttps && pin == null) {
                    // Probably a self-signed certificate, e.g. another phone sharing over HTTPS.
                    val cert = withContext(Dispatchers.IO) {
                        runCatching { CertificatePins.fetchCertificate(base.host, base.port) }.getOrNull()
                    }
                    testing = false
                    if (cert != null) {
                        untrusted = CertificatePins.fingerprint(cert) to "${base.host}:${base.port}"
                        return@launch
                    }
                }
                testing = false
                message = "Could not connect: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Calibre server") },
                navigationIcon = {
                    if (canGoBack) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Optional: browse a library on a computer running calibre. Start its content server " +
                    "(Preferences → Sharing over the net, or “Connect/share”) and enter the address it shows. " +
                    "This also works with another phone sharing its Calibredroid library.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = url, onValueChange = { url = it; message = null },
                label = { Text("Server address") },
                placeholder = { Text("192.168.1.42:8080") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = username, onValueChange = { username = it; message = null },
                label = { Text("Username (if the server requires one)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password, onValueChange = { password = it; message = null },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = !testing && url.isNotBlank(),
                onClick = { connect(pin = null) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Connect")
            }
            message?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }
        }
    }

    untrusted?.let { (fingerprint, server) ->
        AlertDialog(
            onDismissRequest = { untrusted = null },
            title = { Text("Untrusted certificate") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "$server uses a certificate that this phone does not trust, as with another phone " +
                            "sharing its library over HTTPS. Trust it only if this SHA-256 fingerprint is the same " +
                            "as the one shown on the other device (in Calibredroid: Share library on Wi-Fi).",
                    )
                    SelectionContainer {
                        Text(fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { untrusted = null; connect(pin = fingerprint) }) { Text("Trust and connect") }
            },
            dismissButton = { TextButton(onClick = { untrusted = null }) { Text("Cancel") } },
        )
    }
}
