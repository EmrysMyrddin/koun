package com.pixelbrew.koun.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.core.ServerConfig
import com.pixelbrew.koun.model.ServerSetup
import kotlinx.coroutines.launch

/** The dashboard's QR code (« Connecter l'iPhone »), read with Google's scanner, which needs no camera permission. */
fun scanSetupCode(context: Context, onScanned: (ServerConfig) -> Unit, onFailure: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { barcode ->
            val scanned = barcode.rawValue?.let(ServerConfig::fromSetupLink)
            if (scanned == null) onFailure("Ce n'est pas un code Koun. Visez celui de « Connecter l'iPhone ».") else onScanned(scanned)
        }
        .addOnFailureListener { onFailure("Le scanner n'est pas disponible.") }
}

/** Scans and connects from any screen; the main screen's alert says how it went. */
@Composable
fun rememberSetupScan(): () -> Unit {
    val context = LocalContext.current
    return remember(context) {
        {
            scanSetupCode(
                context,
                onScanned = { config -> KounApp.instance.scope.launch { ServerSetup.linkMessage.value = ServerSetup.connect(config).text } },
                onFailure = { ServerSetup.linkMessage.value = it },
            )
        }
    }
}
