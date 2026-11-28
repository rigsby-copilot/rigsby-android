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
import android.widget.Toast
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.location.LocationController
import com.rigsby.operator.location.LocationProtocol
import com.rigsby.operator.location.LocationRecorderService
import com.rigsby.operator.location.LocationStore
import com.rigsby.operator.models.ApiException
import com.rigsby.operator.security.PairingStore
import com.rigsby.operator.security.RigsbyCrypto
import com.rigsby.operator.security.UnlockPatternStore
import com.rigsby.operator.ui.PatternSetupActivity
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import java.net.Inet4Address
import java.net.NetworkInterface

/** Status, pairing and start/stop controls. The phone never decides anything here. */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var pairing: PairingStore
    private lateinit var unlockStore: UnlockPatternStore

    private lateinit var statusText: TextView
    private lateinit var pairingCodeText: TextView
    private lateinit var serverButton: Button
    private lateinit var logText: TextView
    private lateinit var locationText: TextView
    private lateinit var locationPermissionButton: Button
    private lateinit var locationButton: Button

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairing = PairingStore.get(this)
        unlockStore = UnlockPatternStore.get(this)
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
        column.addView(button("Set unlock pattern") {
            startActivity(Intent(this, PatternSetupActivity::class.java))
        })
        column.addView(button("Apps allowed to use the pattern") { editAllowedApps() })
        column.addView(button("Clear unlock pattern") {
            unlockStore.clear()
            refresh()
        })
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
            text = "Location recording"
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(4))
        })
        locationText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, dp(8))
        }
        column.addView(locationText)
        locationPermissionButton = button("Allow location") { requestLocationPermission() }
        column.addView(locationPermissionButton)
        locationButton = button("Start recording") { toggleLocationRecording() }
        column.addView(locationButton)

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

    private fun requestLocationPermission() {
        val wanted = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) {
            // Already granted, or permanently denied: the app's settings page is the only way to change it.
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)),
            )
        } else {
            requestPermissions(wanted.toTypedArray(), REQUEST_LOCATION)
        }
    }

    private fun toggleLocationRecording() {
        val recording = LocationController.isRecording(this)
        // Off the main thread: the controller may be busy with a start requested by the laptop.
        Thread {
            try {
                if (recording) {
                    LocationController.stop(this)
                } else {
                    // Started while the app is visible, so Android always allows the location service.
                    LocationController.start(
                        this, null, LocationProtocol.DEFAULT_INTERVAL_MS, LocationProtocol.DEFAULT_MIN_DISTANCE_M,
                        awaitService = false,
                    )
                }
            } catch (e: ApiException) {
                runOnUiThread { Toast.makeText(this, e.message, Toast.LENGTH_LONG).show() }
            }
        }.start()
        handler.postDelayed({ refresh() }, 500)
    }

    private fun refreshLocation() {
        val permission = LocationController.permission(this)
        val store = LocationStore.get(this)
        val recording = LocationController.isRecording(this)
        val active = store.activeSession()
        val state = when {
            recording -> "recording (session ${LocationProtocol.shortId(active!!.sessionId)})"
            active != null -> "interrupted (session ${LocationProtocol.shortId(active.sessionId)}); tap Start to resume"
            else -> "stopped"
        }
        val permissionText = when (permission) {
            LocationController.Permission.GRANTED -> "precise"
            LocationController.Permission.COARSE_ONLY -> "approximate only (allow precise for GPS)"
            LocationController.Permission.DENIED -> "not allowed"
        }
        val last = (LocationRecorderService.lastFix ?: store.newestFix())?.let { fix ->
            val age = ((System.currentTimeMillis() - fix.recordedAt) / 1000).coerceAtLeast(0)
            "${age}s ago" + (fix.accuracy?.let { " (±${it.toInt()} m)" } ?: "")
        } ?: "none"
        val provider = if (LocationController.chooseProvider(this) == null) "\nLocation is OFF in phone settings" else ""
        locationText.text = "Permission: $permissionText\nState: $state\n" +
            "Buffered fixes: ${store.count()}\nLast fix: $last$provider"
        locationPermissionButton.visibility =
            if (permission == LocationController.Permission.GRANTED) android.view.View.GONE else android.view.View.VISIBLE
        locationButton.text = if (recording) "Stop recording" else "Start recording"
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

    private fun editAllowedApps() {
        val field = android.widget.EditText(this).apply {
            setText(unlockStore.allowedApps().sorted().joinToString("\n"))
            hint = "com.azure.authenticator"
            typeface = Typeface.MONOSPACE
        }
        AlertDialog.Builder(this)
            .setTitle("Apps allowed to use the pattern")
            .setMessage(
                "Besides the lock screen, Rigsby may enter your pattern only in the unlock prompt of these apps " +
                    "(one package name per line), and only after you approve on the laptop each time.",
            )
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                unlockStore.setAllowedApps(field.text.split('\n', ',', ' ').toSet())
                refresh()
            }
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
        val pattern = when {
            !unlockStore.isSaved() -> "not set"
            unlockStore.isPaused() -> "PAUSED after a failed unlock; set it again"
            else -> unlockStore.allowedApps().let { apps ->
                if (apps.isEmpty()) "saved (lock screen only)" else "saved (lock screen + ${apps.sorted().joinToString()})"
            }
        }
        statusText.text = "Accessibility: $accessibility\nServer: $server\nPaired: $paired\n" +
            "Unlock pattern: $pattern\nLast command: $last"
        serverButton.text = if (OperatorService.running) "Stop operator" else "Start operator"
        refreshLocation()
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

    companion object {
        private const val REQUEST_LOCATION = 2
    }
}
