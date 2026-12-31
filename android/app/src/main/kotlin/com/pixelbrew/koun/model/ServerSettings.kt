package com.pixelbrew.koun.model

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.pixelbrew.koun.core.KounClient
import com.pixelbrew.koun.core.ServerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.GeneralSecurityException

/**
 * The server URL lives in the app's preferences; the API key too, encrypted with Tink, whose keyset is itself
 * encrypted by a key that never leaves this phone's Keystore. Neither is in the repository.
 */
class ServerSettings(context: Context) {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)

    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, "keyset", "keys")
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://koun_api_key")
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private val state = MutableStateFlow(load())
    val config: StateFlow<ServerConfig?> = state.asStateFlow()

    private var cached: KounClient? = null

    /** A client for the saved server, or null until it is set up. */
    val client: KounClient?
        get() {
            val config = state.value ?: return null
            return cached?.takeIf { it.config == config } ?: KounClient(config).also { cached = it }
        }

    val savedUrl: String? get() = prefs.getString(URL, null)
    val hasKey: Boolean get() = prefs.contains(KEY)

    /** Saves [url], and [apiKey] unless it is null. */
    fun save(url: String, apiKey: String?) {
        val sealed = apiKey?.let { aead.encrypt(it.toByteArray(), ASSOCIATED_DATA) }
        prefs.edit {
            putString(URL, url)
            if (sealed != null) putString(KEY, Base64.encodeToString(sealed, Base64.NO_WRAP))
        }
        state.value = load()
    }

    private fun load(): ServerConfig? {
        val url = prefs.getString(URL, null)?.let(ServerConfig::parseUrl) ?: return null
        val sealed = prefs.getString(KEY, null) ?: return null
        val key = try {
            String(aead.decrypt(Base64.decode(sealed, Base64.NO_WRAP), ASSOCIATED_DATA))
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (key.isEmpty()) null else ServerConfig(url, key)
    }

    private companion object {
        const val URL = "server_url"
        const val KEY = "api_key"
        val ASSOCIATED_DATA = "koun api key".toByteArray()
    }
}
