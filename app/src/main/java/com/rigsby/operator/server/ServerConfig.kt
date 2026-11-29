package com.rigsby.operator.server

import android.content.Context
import com.rigsby.operator.BuildConfig
import com.rigsby.operator.security.PairingStore

/**
 * The Rigsby server this phone uses: the one it signed in to (kept with the key in PairingStore), else the
 * one built in (RIGSBY_SERVER_URL, see app/build.gradle.kts), which sign-in offers first.
 */
object ServerConfig {
    val builtInUrl: String? = ServerProtocol.normalizeUrl(BuildConfig.SERVER_URL)

    fun url(context: Context): String? = PairingStore.get(context).serverUrl() ?: builtInUrl

    /** For people: wss://host -> https://host. */
    fun display(url: String?): String = (url ?: "no server").trimEnd('/')
        .replace(Regex("^wss://"), "https://").replace(Regex("^ws://"), "http://")

    fun displayUrl(context: Context): String = display(url(context))
}
