package com.rigsby.operator.security

import android.content.Context

/**
 * Holds the key shared with the Rigsby server, from signing in with an emailed code (Enrollment), and
 * which server that was.
 * Signing in again replaces the key, and the server replaces this phone's old key too.
 */
class PairingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rigsby_pairing", Context.MODE_PRIVATE)

    @Volatile
    private var cached: ByteArray? = prefs.getString(KEY, null)?.let { RigsbyCrypto.unb64(it) }

    fun key(): ByteArray? = cached

    fun isPaired(): Boolean = cached != null

    fun keyId(): String? = cached?.let { RigsbyCrypto.keyId(it) }

    fun email(): String? = prefs.getString(EMAIL, null)

    /** The server this phone signed in to (kept after signing out, to offer it at the next sign-in). */
    fun serverUrl(): String? = prefs.getString(SERVER, null)

    fun save(key: ByteArray, email: String, serverUrl: String) {
        prefs.edit().putString(KEY, RigsbyCrypto.b64(key)).putString(EMAIL, email).putString(SERVER, serverUrl).commit()
        cached = key
    }

    fun unpair() {
        prefs.edit().remove(KEY).remove(EMAIL).commit()
        cached = null
    }

    companion object {
        private const val KEY = "shared_key_b64"
        private const val EMAIL = "email"
        private const val SERVER = "server_url"

        @Volatile
        private var instance: PairingStore? = null

        fun get(context: Context): PairingStore =
            instance ?: synchronized(this) { instance ?: PairingStore(context).also { instance = it } }
    }
}
