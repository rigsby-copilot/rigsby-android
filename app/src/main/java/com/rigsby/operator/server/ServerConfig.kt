package com.rigsby.operator.server

import com.rigsby.operator.BuildConfig

/**
 * The Rigsby server's URL, fixed when the app is built (RIGSBY_SERVER_URL, see app/build.gradle.kts).
 * The key from signing in lives in PairingStore.
 */
object ServerConfig {
    val url: String? = ServerProtocol.normalizeUrl(BuildConfig.SERVER_URL)

    /** For people: wss://host -> https://host. */
    val displayUrl: String = BuildConfig.SERVER_URL.trim().trimEnd('/')
        .replace(Regex("^wss://"), "https://").replace(Regex("^ws://"), "http://")
}
