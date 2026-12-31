package com.pixelbrew.koun.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URLDecoder

/** The server's root (`https://koun.example`, paths include `/api`) and the API key. */
data class ServerConfig(val baseUrl: String, val apiKey: String) {
    fun url(path: String): HttpUrl = baseUrl.toHttpUrl().newBuilder().addPathSegments(path).build()

    // The key never goes to logs.
    override fun toString(): String = "ServerConfig($baseUrl)"

    companion object {
        /** Accepts `https://…` and `http://…` (local network, for development), without a trailing `/`. */
        fun parseUrl(text: String): String? {
            val trimmed = text.trim().trimEnd('/')
            val url = trimmed.toHttpUrlOrNull() ?: return null
            return if (url.host.isEmpty()) null else trimmed
        }

        /** The dashboard's QR code (`/connect`): `koun://setup?url=<server>&key=<API key>`, form-encoded. */
        fun fromSetupLink(link: String): ServerConfig? {
            val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "koun" || uri.host != "setup") return null
            val query = uri.rawQuery ?: return null
            val params = query.split('&').mapNotNull { pair ->
                val equals = pair.indexOf('=')
                if (equals < 0) null else decode(pair.substring(0, equals)) to decode(pair.substring(equals + 1))
            }.toMap()
            val baseUrl = params["url"]?.let(::parseUrl) ?: return null
            val apiKey = params["key"]?.takeIf { it.isNotEmpty() } ?: return null
            return ServerConfig(baseUrl, apiKey)
        }

        // The `Charset` overload only exists from Android 13.
        private fun decode(text: String): String = URLDecoder.decode(text, "UTF-8")
    }
}
