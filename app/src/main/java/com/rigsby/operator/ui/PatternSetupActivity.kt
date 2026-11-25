package com.rigsby.operator.ui

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.rigsby.operator.security.UnlockPatternStore

/** Records the user's lock-screen pattern (drawn twice) into [UnlockPatternStore]. */
class PatternSetupActivity : Activity() {
    private var first: List<Int>? = null
    private lateinit var prompt: TextView
    private lateinit var pad: PatternView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the pattern out of screenshots, including Rigsby's own, and the recents preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        val pad24 = dp(24)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad24, pad24, pad24, pad24)
        }
        column.addView(TextView(this).apply {
            text = "Lock screen pattern"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
        })
        column.addView(TextView(this).apply {
            text = "Draw the pattern you use to unlock this phone. Nothing is shown while you draw; the phone " +
                "vibrates on each dot. It is encrypted on this phone and never sent to your laptop. Rigsby only " +
                "draws it on the lock screen, after you approve on the laptop."
            setPadding(0, dp(8), 0, dp(16))
        })
        prompt = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, 0, dp(16))
        }
        column.addView(prompt)
        pad = PatternView(this, ::onPattern)
        column.addView(pad)
        column.addView(CheckBox(this).apply {
            text = "Show pattern while drawing"
            isChecked = false
            setOnCheckedChangeListener { _, checked -> pad.visible = checked }
        })
        column.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(pad24, pad24 + insets.systemWindowInsetTop, pad24, pad24 + insets.systemWindowInsetBottom)
            insets
        }
        setContentView(column)
        showPrompt("Draw your unlock pattern")
    }

    private fun onPattern(dots: List<Int>) {
        if (!UnlockPatternStore.isValid(dots)) {
            showPrompt("Connect at least 4 dots. Try again.")
            return
        }
        val saved = first
        if (saved == null) {
            first = dots
            showPrompt("Draw it again to confirm")
            return
        }
        if (saved != dots) {
            first = null
            showPrompt("Patterns didn't match. Draw your unlock pattern")
            return
        }
        UnlockPatternStore.get(this).save(dots)
        Toast.makeText(this, "Unlock pattern saved", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun showPrompt(text: String) {
        prompt.text = text
        pad.postDelayed({ pad.reset() }, 300)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
