package com.pixelbrew.koun.model

import com.pixelbrew.koun.KounApp
import com.pixelbrew.koun.core.KounClient
import com.pixelbrew.koun.core.KounException
import com.pixelbrew.koun.core.ServerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl

/** A message to show, and whether it is good news. */
data class SetupMessage(val text: String, val ok: Boolean)

/**
 * Connects the app to a server from the dashboard's QR code (`koun://setup?…`), whether it was scanned in the
 * app or opened from the camera, or from the fields of the settings.
 */
object ServerSetup {
    /** What the last `koun://setup` link gave, for the alert of the main screen. */
    val linkMessage = MutableStateFlow<String?>(null)

    /** Saves the server and the key, then checks them. Uploads waiting out a back-off start again. */
    suspend fun connect(config: ServerConfig): SetupMessage {
        val app = KounApp.instance
        try {
            app.settings.save(config.baseUrl, config.apiKey)
        } catch (error: Exception) {
            return SetupMessage("Impossible d'enregistrer la clé : ${error.message}", false)
        }
        val message = check(config)
        Uploader.sync(app, now = true)
        return message
    }

    private suspend fun check(config: ServerConfig): SetupMessage {
        if (!LocalNetwork.ensure(KounApp.instance, config.baseUrl)) return SetupMessage("Réglages enregistrés. ${LocalNetwork.DENIED}", false)
        return try {
            KounClient(config).captures()
            SetupMessage("Connecté à ${config.baseUrl.toHttpUrl().host}.", true)
        } catch (_: KounException.Unauthorized) {
            SetupMessage("Le serveur répond, mais la clé API est refusée.", false)
        } catch (error: KounException) {
            SetupMessage("Réglages enregistrés, mais le serveur ne répond pas : ${error.message?.replaceFirstChar { it.lowercase() }}", false)
        }
    }

    /** Checks a server without saving it. */
    suspend fun test(config: ServerConfig): SetupMessage {
        if (!LocalNetwork.ensure(KounApp.instance, config.baseUrl)) return SetupMessage(LocalNetwork.DENIED, false)
        return try {
            val captures = KounClient(config).captures()
            SetupMessage("Connexion réussie (${captures.size} captures sur le serveur).", true)
        } catch (_: KounException.Unauthorized) {
            SetupMessage("Le serveur répond, mais la clé API est refusée.", false)
        } catch (error: KounException) {
            SetupMessage(error.message.orEmpty(), false)
        }
    }

    /** A `koun://setup` link: connects, and leaves the outcome in [linkMessage]. */
    suspend fun open(link: String) {
        val config = ServerConfig.fromSetupLink(link)
        linkMessage.value = if (config == null) "Ce code de connexion est illisible." else connect(config).text
    }
}
