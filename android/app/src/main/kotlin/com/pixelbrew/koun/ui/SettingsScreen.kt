package com.pixelbrew.koun.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.core.LocalCapture
import com.pixelbrew.koun.core.ServerConfig
import com.pixelbrew.koun.model.LocalNetwork
import com.pixelbrew.koun.model.ServerSetup
import com.pixelbrew.koun.model.Uploader
import com.pixelbrew.koun.model.SetupMessage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val settings = KounApp.instance.settings
    val config by settings.config.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf(settings.savedUrl.orEmpty()) }
    var key by rememberSaveable { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(settings.hasKey) }
    var message by remember { mutableStateOf<SetupMessage?>(null) }
    var testing by remember { mutableStateOf(false) }

    // Also when the screen first appears: the settings may have been set from the QR code before this tab
    // was ever opened.
    LaunchedEffect(config) {
        url = settings.savedUrl.orEmpty()
        hasKey = settings.hasKey
    }

    fun enteredConfig(): ServerConfig? {
        val baseUrl = ServerConfig.parseUrl(url)
        if (baseUrl == null) {
            message = SetupMessage("Adresse invalide : elle doit commencer par https:// (ou http:// sur le réseau local).", false)
            return null
        }
        val apiKey = key.trim()
        val saved = settings.config.value
        if (apiKey.isEmpty() && saved != null) return ServerConfig(baseUrl, saved.apiKey)
        if (apiKey.isEmpty()) {
            message = SetupMessage("Entrez la clé API.", false)
            return null
        }
        return ServerConfig(baseUrl, apiKey)
    }

    // Saves the server and the key, and checks them (typed in, or scanned).
    fun connect(entered: ServerConfig) {
        scope.launch {
            testing = true
            message = ServerSetup.connect(entered)
            testing = false
            key = ""
            hasKey = settings.hasKey
        }
    }

    fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode ->
                val scanned = barcode.rawValue?.let(ServerConfig::fromSetupLink)
                if (scanned == null) {
                    message = SetupMessage("Ce n'est pas un code Koun. Visez celui de « Connecter l'iPhone ».", false)
                } else {
                    connect(scanned)
                }
            }
            .addOnFailureListener { message = SetupMessage("Le scanner n'est pas disponible.", false) }
    }

    val hasChanges = key.isNotBlank() || ServerConfig.parseUrl(url) != config?.baseUrl

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Réglages") },
                actions = {
                    TextButton(onClick = { enteredConfig()?.let(::connect) }, enabled = hasChanges && !testing) {
                        Text("Enregistrer")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            ListItem(
                headlineContent = { Text("Scanner le code du tableau de bord") },
                leadingContent = { Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable(enabled = !testing, onClick = ::scan),
            )
            Footer("Sur le tableau de bord, ouvrez « Connecter l'iPhone » et scannez le code. Ou entrez l'adresse et la clé ci-dessous.")

            SectionHeader("Serveur")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Adresse") },
                    placeholder = { Text("https://koun.example") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(if (hasKey) "Clé API (enregistrée)" else "Clé API") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = {
                            val entered = enteredConfig() ?: return@FilledTonalButton
                            scope.launch {
                                testing = true
                                message = ServerSetup.test(entered)
                                testing = false
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text("Tester la connexion")
                    }
                    if (testing) {
                        Spacer(Modifier.width(12.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }
            val shown = message
            when {
                testing -> Footer("Connexion…")
                shown != null -> Footer(shown.text, color = if (shown.ok) Koun.colors.ok else Koun.colors.danger)
            }
            LocalNetworkNotice(config?.baseUrl)
            Uploads()
        }
    }
}

@Composable
private fun Uploads() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val local by KounApp.instance.library.local.collectAsStateWithLifecycle()
    val pending = local.filter { it.state == LocalCapture.State.Pending }

    SectionHeader("Envois")
    ListItem(
        headlineContent = { Text("En attente d'envoi") },
        trailingContent = { Text("${pending.size}", style = MaterialTheme.typography.bodyLarge) },
    )
    pending.firstNotNullOfOrNull { it.lastError }?.let { Footer(it) }
    TextButton(
        onClick = { scope.launch { Uploader.sync(context, now = true) } },
        enabled = pending.isNotEmpty(),
        modifier = Modifier.padding(horizontal = 4.dp),
    ) {
        Text("Tout renvoyer maintenant")
    }
}

/** When Android blocks the way to a server on the local network. */
@Composable
private fun LocalNetworkNotice(baseUrl: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var blocked by remember { mutableStateOf(false) }
    suspend fun check() {
        blocked = baseUrl != null && !LocalNetwork.isGranted(context) && LocalNetwork.isLocal(baseUrl)
    }
    LifecycleResumeEffect(baseUrl) {
        val job = scope.launch { check() }
        onPauseOrDispose { job.cancel() }
    }
    if (!blocked) return

    SectionHeader("Réseau local")
    Footer(LocalNetwork.DENIED, color = Koun.colors.warn)
    TextButton(
        onClick = {
            scope.launch {
                // Once refused, Android stops asking: the app's settings are the only way left.
                if (LocalNetwork.requester?.invoke() != true) {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                }
                check()
            }
        },
        modifier = Modifier.padding(horizontal = 4.dp),
    ) {
        Text("Autoriser")
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
fun Footer(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}
