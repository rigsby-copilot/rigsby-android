package com.rigsby.operator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.security.PairingStore
import com.rigsby.operator.security.RigsbyCrypto
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import java.net.Inet4Address
import java.net.NetworkInterface

/** Status, pairing and start/stop controls. The phone never decides anything here. */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var pairing: PairingStore

    private lateinit var statusText: TextView
    private lateinit var pairingCodeText: TextView
    private lateinit var serverButton: Button
    private lateinit var logText: TextView

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairing = PairingStore.get(this)
        setContentView(buildLayout())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
    }

    override fun onPause() {
        handler.removeCallbacks(refresher)
        super.onPause()
    }

    private fun buildLayout(): ScrollView {
        val pad = dp(20)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        column.addView(TextView(this).apply {
            text = "Rigsby Operator"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
        })
        statusText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(12), 0, dp(12))
        }
        column.addView(statusText)

        column.addView(button("Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        serverButton = button("Start operator") {
            if (OperatorService.running) OperatorService.stop(this) else OperatorService.start(this)
            handler.postDelayed({ refresh() }, 300)
        }
        column.addView(serverButton)
        column.addView(button("Pair a laptop") { confirmPairing() })
        column.addView(button("Unpair") {
            pairing.unpair()
            pairingCodeText.text = ""
            refresh()
        })

        pairingCodeText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(16))
            setTextIsSelectable(true)
        }
        column.addView(pairingCodeText)

        column.addView(TextView(this).apply {
            text = "Activity"
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(4))
        })
        logText = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        column.addView(logText)
        return ScrollView(this).apply {
            addView(column)
            // Android 15+ draws edge-to-edge; keep content clear of the status and navigation bars.
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
                insets
            }
        }
    }

    private fun confirmPairing() {
        val message = if (pairing.isPaired()) {
            "This replaces the current pairing. The previously paired laptop will stop working."
        } else {
            "A one-time code will be shown. Enter it on your laptop with `rigsby pair`."
        }
        AlertDialog.Builder(this)
            .setTitle("Pair a laptop?")
            .setMessage(message)
            .setPositiveButton("Show code") { _, _ -> startPairing() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startPairing() {
        val code = RigsbyCrypto.generatePairingCode()
        pairingCodeText.text = "Deriving key…"
        Thread {
            val keyId = pairing.pairWithCode(code)
            runOnUiThread {
                pairingCodeText.text = "$code\n\nfingerprint $keyId"
                refresh()
            }
        }.start()
    }

    private fun refresh() {
        val accessibility = when {
            RigsbyAccessibilityService.instance != null -> "connected"
            RigsbyAccessibilityService.isEnabledInSettings(this) -> "enabled, waiting to connect"
            else -> "OFF: enable it in accessibility settings"
        }
        val address = localIpv4() ?: "no Wi-Fi address"
        val server = if (OperatorService.running) "running at $address:${BuildConfigValues.PORT}" else "stopped"
        val paired = pairing.keyId()?.let { "yes (fingerprint $it)" } ?: "no"
        val last = OperatorLog.lastRequestAtMs.takeIf { it > 0 }
            ?.let { "${(System.currentTimeMillis() - it) / 1000}s ago" } ?: "never"
        statusText.text = "Accessibility: $accessibility\nServer: $server\nPaired: $paired\nLast command: $last"
        serverButton.text = if (OperatorService.running) "Stop operator" else "Start operator"
        logText.text = OperatorLog.snapshot().joinToString("\n")
    }

    private fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
