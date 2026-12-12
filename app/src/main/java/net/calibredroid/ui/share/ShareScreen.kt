package net.calibredroid.ui.share

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.calibredroid.platform.ServerController
import net.calibredroid.platform.ServerState
import net.calibredroid.server.ServerConfig
import net.calibredroid.ui.theme.CalibredroidTheme

/** Why the screen asks about the notification permission. */
private enum class NotificationPrompt { RATIONALE, SETTINGS }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun ShareRoute(controller: ServerController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Read once: the password is decrypted with the Keystore.
    val initialConfig = remember { controller.settings.load() }
    var fingerprint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { fingerprint = withContext(Dispatchers.IO) { controller.certificateFingerprint() } }

    // Android 13+: the "sharing" notification (with its Stop button) needs permission.
    // The server runs either way; the user is asked once, told why if they declined before,
    // and pointed to the app's settings if Android no longer shows the question.
    var prompt by remember { mutableStateOf<NotificationPrompt?>(null) }
    var pointedToSettings by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val activity = context.findActivity()
        if (!granted && !pointedToSettings && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        ) {
            prompt = NotificationPrompt.SETTINGS
        }
    }
    fun askForNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) return
        val activity = context.findActivity()
        if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)) {
            prompt = NotificationPrompt.RATIONALE
        } else {
            notificationPermission.launch(permission)
        }
    }

    ShareScreen(
        state = state,
        initial = initialConfig,
        onBack = onBack,
        onStart = { config ->
            controller.start(config)
            askForNotifications()
        },
        onStop = controller::stop,
        onNewCertificate = { scope.launch { fingerprint = withContext(Dispatchers.IO) { controller.newCertificate() } } },
        certificateFingerprint = fingerprint,
    )

    when (prompt) {
        NotificationPrompt.RATIONALE -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("Show the sharing notification?") },
            text = {
                Text(
                    "While the library is shared, a notification shows its address and a Stop button, " +
                        "so you can see that other devices can reach your books and stop sharing from anywhere.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { prompt = null }) { Text("Not now") } },
        )
        NotificationPrompt.SETTINGS -> AlertDialog(
            onDismissRequest = { prompt = null; pointedToSettings = true },
            title = { Text("Notifications are off") },
            text = {
                Text(
                    "The library is shared, but without its notification you will not see that it is running " +
                        "or have a Stop button outside the app. You can turn notifications on in the app's settings.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    pointedToSettings = true
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { prompt = null; pointedToSettings = true }) { Text("Not now") } },
        )
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(
    state: ServerState,
    initial: ServerConfig,
    onBack: () -> Unit,
    onStart: (ServerConfig) -> Unit,
    onStop: () -> Unit,
    onNewCertificate: () -> Unit = {},
    certificateFingerprint: String? = null,
) {
    var port by rememberSaveable { mutableStateOf(initial.port.toString()) }
    var requireLogin by rememberSaveable { mutableStateOf(initial.requiresLogin) }
    var username by rememberSaveable { mutableStateOf(initial.username) }
    var password by rememberSaveable { mutableStateOf(initial.password) }
    var basicAuth by rememberSaveable { mutableStateOf(initial.basicAuth) }
    var allowChanges by rememberSaveable { mutableStateOf(initial.allowChanges) }
    var https by rememberSaveable { mutableStateOf(initial.https) }

    val portValue = port.toIntOrNull()?.takeIf { it in 1024..65535 }
    val valid = portValue != null && (!requireLogin || (username.isNotBlank() && password.isNotEmpty()))
    val editable = !state.running && !state.starting

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Share library on Wi-Fi") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Runs a calibre-compatible content server on this phone. Other devices on the same " +
                    "network can browse and download your books with a web browser, an e-reader app (OPDS), " +
                    "Calibredroid on another phone, or any calibre content server client.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        state.running -> {
                            Text("Sharing", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            if (state.urls.isEmpty()) {
                                Text("No Wi-Fi or hotspot address found. Connect to a network to reach the library.")
                            }
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    state.urls.forEach { url ->
                                        Text("Browser or calibre client:", style = MaterialTheme.typography.labelMedium)
                                        Text(url, fontFamily = FontFamily.Monospace)
                                        Text("E-reader apps (OPDS):", style = MaterialTheme.typography.labelMedium)
                                        Text(url + "opds", fontFamily = FontFamily.Monospace)
                                        Text("OPDS 2 apps (streams CBZ comics page by page):", style = MaterialTheme.typography.labelMedium)
                                        Text(url + "opds2", fontFamily = FontFamily.Monospace)
                                        if (state.allowChanges) {
                                            Text("KOReader progress sync (custom sync server):", style = MaterialTheme.typography.labelMedium)
                                            Text(url + "kosync", fontFamily = FontFamily.Monospace)
                                            Text("Add books from a browser:", style = MaterialTheme.typography.labelMedium)
                                            Text(url + "upload", fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }
                            }
                            if (state.requiresLogin) Text("Login required", style = MaterialTheme.typography.bodySmall)
                            state.certificateFingerprint?.let { fp ->
                                Text("HTTPS certificate fingerprint (SHA-256):", style = MaterialTheme.typography.labelMedium)
                                SelectionContainer { Text(fp, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                                Text(
                                    "Browsers warn about this self-signed certificate. Check that the fingerprint they show matches, then continue.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            OutlinedButton(onClick = onStop) { Text("Stop sharing") }
                        }
                        state.starting -> Text("Starting…")
                        else -> {
                            Text("Not sharing", style = MaterialTheme.typography.titleMedium)
                            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            Button(enabled = valid, onClick = {
                                onStart(
                                    ServerConfig(
                                        port = portValue!!,
                                        username = if (requireLogin) username.trim() else "",
                                        password = if (requireLogin) password else "",
                                        basicAuth = basicAuth,
                                        allowChanges = allowChanges,
                                        https = https,
                                    )
                                )
                            }) { Text("Start sharing") }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) },
                label = { Text("Port") }, singleLine = true, enabled = editable,
                isError = portValue == null,
                supportingText = { if (portValue == null) Text("1024 to 65535") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow("Require a username and password", requireLogin, editable) { requireLogin = it }
            if (requireLogin) {
                OutlinedTextField(
                    value = username, onValueChange = { username = it }, label = { Text("Username") },
                    singleLine = true, enabled = editable, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, label = { Text("Password") },
                    singleLine = true, enabled = editable, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow("Basic login (for e-reader apps without Digest support)", basicAuth, editable) { basicAuth = it }
                if (basicAuth && !https) {
                    Text(
                        "Basic login sends the password unencrypted over plain HTTP. Use it only on networks you trust.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            SwitchRow("Use HTTPS (self-signed certificate)", https, editable) { https = it }
            if (https) {
                Text(
                    "Encrypts the connection, which protects passwords and makes Basic login safe. The certificate is " +
                        "made on this phone, so browsers and apps ask you to accept it once. Some e-reader apps do not " +
                        "accept self-signed certificates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (editable) {
                    certificateFingerprint?.let {
                        Text("Current certificate (SHA-256): $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = onNewCertificate) { Text("Make a new certificate") }
                }
            }
            SwitchRow("Allow adding books and syncing reading positions", allowChanges, editable) { allowChanges = it }
            Text(
                "Lets other devices upload books from a web browser or a calibre client, and lets KOReader " +
                    "sync its reading position here. Turn on a login too if others use your network.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Sharing stops when you tap Stop, here or in the notification.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Preview(name = "Sharing")
@Composable
private fun ShareScreenPreview() {
    CalibredroidTheme {
        ShareScreen(
            state = ServerState(running = true, urls = listOf("http://192.168.1.20:8080/"), requiresLogin = true, allowChanges = true),
            initial = ServerConfig(username = "reader", password = "x"),
            onBack = {}, onStart = {}, onStop = {},
        )
    }
}
