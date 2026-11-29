package com.rigsby.operator.voice

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Push-to-talk on the phone: a small panel that listens until you tap Done (pauses don't end it), then
 * sends what you said to Rigsby ([PhoneVoice]) and closes. Opened by the app's "Speak a command" button,
 * the notification's "Speak" action and the "Speak to Rigsby" Quick Settings tile.
 *
 * Android's recognizer ends a session on its own when you go quiet, so each session's text is kept and a
 * new session starts right away, until Done or Cancel. Needs the microphone permission; without it this
 * falls back to the system recognizer screen (which does stop by itself when you stop speaking).
 */
class VoiceCommandActivity : Activity() {
    private var recognizer: SpeechRecognizer? = null
    private val heard = mutableListOf<String>()  // finished sessions
    private var partial = ""                       // the session in progress
    private var finishing = false                  // Done tapped: send once the last session's text is in
    private var closed = false
    private lateinit var status: TextView
    private lateinit var transcript: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return  // the system recognizer's result is on its way (fallback)
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            systemRecognizer()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startPanel()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), PERMISSION_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startPanel() else systemRecognizer()
    }

    // Listening until tapped ------------------------------------------------------------------

    private fun startPanel() {
        setFinishOnTouchOutside(false)
        val pad = (20 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { text = "Listening… tap Done when you've finished"; textSize = 16f }
        transcript = TextView(this).apply { textSize = 18f; setPadding(0, pad / 2, 0, pad / 2); minLines = 2 }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(Button(this@VoiceCommandActivity).apply { text = "Cancel"; setOnClickListener { cancel() } })
            addView(Button(this@VoiceCommandActivity).apply { text = "Done"; setOnClickListener { done() } })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            addView(status)
            addView(transcript)
            addView(buttons)
        })
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply { setRecognitionListener(listener) }
        listen()
    }

    private fun listen() {
        if (closed || finishing) return
        partial = ""
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // A hint only (many recognizers ignore it): wait longer before ending a session on silence.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
        recognizer?.startListening(intent)
    }

    private fun text(): String = (heard + partial).filter { it.isNotBlank() }.joinToString(" ").trim()

    private fun showText() {
        transcript.text = text()
    }

    private val listener = object : RecognitionListener {
        override fun onPartialResults(results: Bundle?) {
            partial = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            showText()
        }

        override fun onResults(results: Bundle?) {
            val said = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                .orEmpty().ifBlank { partial }
            partial = ""
            if (said.isNotBlank()) heard += said
            showText()
            if (finishing) send() else listen()  // a pause ended the session: keep listening
        }

        override fun onError(error: Int) {
            if (partial.isNotBlank()) heard += partial
            partial = ""
            when {
                finishing -> send()
                error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    Toast.makeText(this@VoiceCommandActivity, "Rigsby needs the microphone.", Toast.LENGTH_LONG).show()
                    close()
                }
                // No speech, a timeout, or a busy recognizer: just start listening again.
                else -> listen()
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun done() {
        if (finishing || closed) return
        finishing = true
        status.text = "Sending…"
        // stopListening delivers the last results (onResults / onError), which sends. If nothing comes, send anyway.
        recognizer?.stopListening()
        transcript.postDelayed({ send() }, 1500)
    }

    private fun send() {
        if (closed) return
        val said = text()
        close()
        PhoneVoice.send(this, said)
    }

    private fun cancel() {
        close()
    }

    @Deprecated("Back cancels")
    override fun onBackPressed() {
        cancel()
    }

    // Fallback: the system recognizer screen --------------------------------------------------

    private fun systemRecognizer() {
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

    @Deprecated("Activity result API is overkill for one activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            PhoneVoice.send(this, text)
        }
        close()
    }

    override fun onDestroy() {
        closed = true
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    private fun close() {
        if (closed && isFinishing) return
        closed = true
        recognizer?.cancel()
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private companion object {
        const val REQUEST = 7
        const val PERMISSION_REQUEST = 8
    }
}
