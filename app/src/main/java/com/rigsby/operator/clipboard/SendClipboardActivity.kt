package com.rigsby.operator.clipboard

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle

/**
 * An invisible activity that sends text to your other devices: shared text (Share → Send to Rigsby),
 * or the clipboard, read once this activity has focus (Android 10+ allows reading only then). Opened
 * by the notification's "Send clipboard" action and the Quick Settings tile.
 */
class SendClipboardActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_SEND) {
            finishWith(intent.getStringExtra(Intent.EXTRA_TEXT))
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !done) {
            val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            finishWith(text)
        }
    }

    private fun finishWith(text: String?) {
        if (done) return
        done = true
        ClipboardShare.send(this, text)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
