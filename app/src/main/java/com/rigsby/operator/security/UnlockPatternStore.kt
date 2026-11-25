package com.rigsby.operator.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The user's lock-screen pattern, encrypted with a non-exportable Android Keystore key.
 * It never leaves the phone: no endpoint returns it. Dots are numbered 0-8, row by row.
 * Besides the lock screen it may only be drawn on the unlock prompt of apps in [allowedApps].
 *
 * After a failed unlock, replay is paused until the pattern is saved again, so a wrong
 * pattern can never burn through the lock screen's attempts.
 */
class UnlockPatternStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rigsby_unlock", Context.MODE_PRIVATE)

    fun isSaved(): Boolean = prefs.contains(KEY_CT)

    fun isPaused(): Boolean = prefs.getBoolean(KEY_PAUSED, false)

    /** Apps whose own unlock prompt may receive the pattern. Editable only in the phone's UI. */
    fun allowedApps(): Set<String> = prefs.getStringSet(KEY_APPS, emptySet())!!.toSet()

    fun setAllowedApps(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_APPS, packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()).apply()
    }

    fun pause() {
        prefs.edit().putBoolean(KEY_PAUSED, true).apply()
    }

    fun save(dots: List<Int>) {
        require(isValid(dots)) { "A pattern connects 4 to 9 distinct dots" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(dots.joinToString(",").toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_IV, RigsbyCrypto.b64(cipher.iv))
            .putString(KEY_CT, RigsbyCrypto.b64(ct))
            .putBoolean(KEY_PAUSED, false)
            .commit()
    }

    fun load(): List<Int>? {
        val iv = prefs.getString(KEY_IV, null) ?: return null
        val ct = prefs.getString(KEY_CT, null) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, RigsbyCrypto.unb64(iv)))
        return String(cipher.doFinal(RigsbyCrypto.unb64(ct)), Charsets.UTF_8).split(',').map { it.toInt() }
    }

    fun clear() {
        prefs.edit().remove(KEY_IV).remove(KEY_CT).remove(KEY_PAUSED).commit()
        keyStore().deleteEntry(ALIAS)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun key(): SecretKey {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "rigsby_unlock_pattern"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_IV = "iv"
        private const val KEY_CT = "ct"
        private const val KEY_PAUSED = "paused_after_failure"
        private const val KEY_APPS = "allowed_apps"

        fun isValid(dots: List<Int>): Boolean =
            dots.size in 4..9 && dots.all { it in 0..8 } && dots.toSet().size == dots.size

        @Volatile
        private var instance: UnlockPatternStore? = null

        fun get(context: Context): UnlockPatternStore =
            instance ?: synchronized(this) { instance ?: UnlockPatternStore(context).also { instance = it } }
    }
}
