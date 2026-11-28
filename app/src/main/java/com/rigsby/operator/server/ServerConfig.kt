package com.rigsby.operator.server

import android.content.Context

/** The Rigsby server's URL (app-private preferences). The pairing key lives in PairingStore. */
class ServerConfig private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rigsby_server", Context.MODE_PRIVATE)

    fun url(): String? = prefs.getString(URL, null)

    /** Saves the URL, or throws IllegalArgumentException if it is not usable. */
    fun setUrl(input: String?) {
        val url = ServerProtocol.normalizeUrl(input)
            ?: throw IllegalArgumentException("The server URL should look like https://rigsby.example.com or 192.168.1.5:8770")
        prefs.edit().putString(URL, url).commit()
    }

    companion object {
        private const val URL = "url"

        @Volatile
        private var instance: ServerConfig? = null

        fun get(context: Context): ServerConfig =
            instance ?: synchronized(this) { instance ?: ServerConfig(context).also { instance = it } }
    }
}
