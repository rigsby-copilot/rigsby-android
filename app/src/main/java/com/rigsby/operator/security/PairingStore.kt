package com.rigsby.operator.security

import android.content.Context

/**
 * Holds the key shared with the paired Rigsby server. Pairing again replaces the key,
 * which revokes the previous one. The pairing code itself is never stored.
 */
class PairingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rigsby_pairing", Context.MODE_PRIVATE)

    @Volatile
    private var cached: ByteArray? = prefs.getString(KEY, null)?.let { RigsbyCrypto.unb64(it) }

    fun key(): ByteArray? = cached

    fun isPaired(): Boolean = cached != null

    fun keyId(): String? = cached?.let { RigsbyCrypto.keyId(it) }

    /** Derives and stores the key for [code]. Slow (PBKDF2): call off the main thread. */
    fun pairWithCode(code: String): String {
        val key = RigsbyCrypto.deriveKey(code)
        prefs.edit().putString(KEY, RigsbyCrypto.b64(key)).commit()
        cached = key
        return RigsbyCrypto.keyId(key)
    }

    fun unpair() {
        prefs.edit().remove(KEY).commit()
        cached = null
    }

    companion object {
        private const val KEY = "shared_key_b64"

        @Volatile
        private var instance: PairingStore? = null

        fun get(context: Context): PairingStore =
            instance ?: synchronized(this) { instance ?: PairingStore(context).also { instance = it } }
    }
}
