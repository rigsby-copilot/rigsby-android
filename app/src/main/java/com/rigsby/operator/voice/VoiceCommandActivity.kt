package com.rigsby.operator.voice

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Push-to-talk on the phone: an invisible activity that opens Android's speech recognizer, then sends
 * what you said to Rigsby ([PhoneVoice]) and closes. Opened by the app's "Speak a command" button, the
 * notification's "Speak" action and the "Speak to Rigsby" Quick Settings tile. The recognizer's own
 * screen asks for the microphone, so this app needs no microphone permission.
 */
class VoiceCommandActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return  // the recognizer's result is on its way
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Tell Rigsby what to do")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "This phone has no speech recognizer (install Google's).", Toast.LENGTH_LONG).show()
            close()
        }
    }

    @Deprecated("Activity result API is overkill for one invisible activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            PhoneVoice.send(this, text)
        }
        close()
    }

    private fun close() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private companion object {
        const val REQUEST = 7
    }
}
