package com.pixelbrew.koun.model

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

/**
 * From Android 17, an app that targets it cannot reach the local network, where the home server is, until the
 * user allows it ("Appareils à proximité", `ACCESS_LOCAL_NETWORK`); until then, connections time out. Like
 * iOS's local network prompt, the setup asks before it checks the server.
 */
object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Shows the system's question and returns the answer; set by the visible activity. */
    var requester: (suspend () -> Boolean)? = null

    fun isGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** The server's name gives a private or link-local address (DNS itself is allowed). */
    suspend fun isLocal(baseUrl: String): Boolean = withContext(Dispatchers.IO) {
        val host = baseUrl.toHttpUrlOrNull()?.host ?: return@withContext false
        runCatching { InetAddress.getAllByName(host).any { it.isSiteLocalAddress || it.isLinkLocalAddress } }.getOrDefault(false)
    }

    /** Whether the app may reach [baseUrl], after asking when it is on the local network. */
    suspend fun ensure(context: Context, baseUrl: String): Boolean {
        if (isGranted(context) || !isLocal(baseUrl)) return true
        return requester?.invoke() ?: false
    }

    const val DENIED = "Koun n'a pas accès au réseau local : autorisez « Appareils à proximité » dans les réglages de l'app."
}
