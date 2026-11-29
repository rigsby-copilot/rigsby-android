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
import java.util.Optional
import com.rigsby.operator.accessibility.RigsbyAccessibilityService
import com.rigsby.operator.memory.MemoryReplica
import com.rigsby.operator.security.PairingStore
import com.rigsby.operator.security.RigsbyCrypto
import com.rigsby.operator.security.UnlockPatternStore
import com.rigsby.operator.ui.PatternSetupActivity
import com.rigsby.operator.server.Enrollment
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import com.rigsby.operator.server.ServerConfig
import com.rigsby.operator.server.ServerProtocol
import com.rigsby.operator.server.ServerLink

/**
 * Sign in (once), start/stop Rigsby, and its status: like `rigsby setup | start | stop | status` on a laptop.
 * The server is the one you sign in to (ServerConfig; the built-in one is offered first). The phone never decides anything here.
 */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var pairing: PairingStore
    private lateinit var unlockStore: UnlockPatternStore

    private lateinit var statusText: TextView
    private lateinit var pairingCodeText: TextView
    private lateinit var serverButton: Button
    private lateinit var accountButton: Button
    @Volatile private var memorySummary: MemoryReplica.Summary? = null
    private var memoryCheckedAtMs = 0L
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
            text = "Rigsby"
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
        serverButton = button("Start Rigsby") {
            if (OperatorService.running) {
                OperatorService.stop(this)
            } else if (pairing.keyId() == null) {
                signIn()
            } else {
                OperatorService.start(this)
            }
            handler.postDelayed({ refresh() }, 300)
        }
        column.addView(serverButton)
        accountButton = button("Sign in with email") { if (pairing.keyId() == null) signIn() else signOut() }
        column.addView(accountButton)
        column.addView(button("Speak a command") {
            startActivity(Intent(this, com.rigsby.operator.voice.VoiceCommandActivity::class.java))
        })
        column.addView(button("Type a command") { typeCommand() })
        column.addView(button("View jobs") { viewJobs() })
        column.addView(button("View memory") { viewMemory() })
        column.addView(button("Rooms") { viewRooms() })
        column.addView(button("Atlas: record rides") {
            startActivity(Intent(this, com.rigsby.operator.atlas.AtlasActivity::class.java))
        })
        column.addView(button("Send clipboard") {
            // In front, so the clipboard can be read here directly.
            val clip = getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            com.rigsby.operator.clipboard.ClipboardShare.send(this, text)
        })
        column.addView(button("Set unlock pattern") {
            startActivity(Intent(this, PatternSetupActivity::class.java))
        })
        column.addView(button("Apps allowed to use the pattern") { editAllowedApps() })
        column.addView(button("Clear unlock pattern") {
            unlockStore.clear()
            refresh()
        })

        pairingCodeText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(16))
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

    /** Email -> the server emails a 6-digit code -> type it -> the phone and server derive a shared key. */
    private fun signIn() {
        val serverField = android.widget.EditText(this).apply {
            setText(ServerConfig.url(this@MainActivity)?.let { ServerConfig.display(it) }.orEmpty())
            hint = "https://your-rigsby-server"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val field = android.widget.EditText(this).apply {
            setText(pairing.email().orEmpty())
            hint = "you@example.com"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            isSingleLine = true
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(this@MainActivity).apply { text = "Server" })
            addView(serverField)
            addView(TextView(this@MainActivity).apply { text = "Email"; setPadding(0, dp(12), 0, 0) })
            addView(field)
        }
        AlertDialog.Builder(this)
            .setTitle("Sign in with email")
            .setMessage("Your Rigsby server emails a 6-digit code to this address if it may sign in there. Use your own " +
                "server's address, or keep the one shown.")
            .setView(form)
            .setPositiveButton("Send code") { _, _ ->
                val url = try {
                    ServerProtocol.cleanServerUrl(serverField.text.toString())
                } catch (e: IllegalArgumentException) {
                    AlertDialog.Builder(this).setMessage(e.message).setPositiveButton("OK") { _, _ -> signIn() }.show()
                    return@setPositiveButton
                }
                runSignIn(url, field.text.toString().trim())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runSignIn(url: String, email: String) {
        pairingCodeText.text = "Asking the server for a code…"
        val answers = java.util.concurrent.LinkedBlockingQueue<Optional<String>>()
        Thread {
            val result = runCatching {
                Enrollment(url, email, "${Build.MANUFACTURER} ${Build.MODEL}").run(
                    onCodeSent = { runOnUiThread { pairingCodeText.text = "Check $email for the code." } },
                    askCode = { error ->
                        runOnUiThread { askForCode(email, error, answers) }
                        answers.take().orElse(null)
                    },
                )
            }
            runOnUiThread {
                result.onSuccess { key ->
                    pairing.save(key, email, url)
                    pairingCodeText.text = "Signed in as $email (fingerprint ${RigsbyCrypto.keyId(key)})."
                    // Signed in once; Rigsby runs from now on until it is stopped here.
                    if (OperatorService.running) OperatorService.link?.reconnect() else OperatorService.start(this)
                }.onFailure { e ->
                    pairingCodeText.text = "Not signed in: ${e.message}"
                }
                refresh()
            }
        }.start()
    }

    /** The job list your laptops share, to view: tap a job for its details (and Cancel). Jobs are started
     *  by a command, spoken or typed ("…on office mac" picks the laptop). */
    private fun viewJobs() {
        val jobs = com.rigsby.operator.jobs.PhoneJobs
        val header = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(24), dp(4), dp(24), dp(8))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val update: () -> Unit = {
            header.text = when {
                jobs.error != null -> jobs.error
                !jobs.loaded -> "Asking your laptops…"
                jobs.laptops.isEmpty() -> "No laptop is online; jobs show as last known."
                else -> jobs.laptops.joinToString("\n") { lap ->
                    lap.optString("name") + if (lap.optBoolean("available")) ": takes jobs" else ": no jobs (${lap.optString("reason")})"
                }
            }
            list.removeAllViews()
            if (jobs.loaded && jobs.jobs.isEmpty()) {
                list.addView(TextView(this).apply { text = "No jobs yet."; setPadding(dp(24), dp(8), dp(24), dp(8)) })
            }
            jobs.jobs.forEach { job ->
                list.addView(TextView(this).apply {
                    text = jobs.row(job)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setPadding(dp(24), dp(10), dp(24), dp(10))
                    if (jobs.isFinished(job)) alpha = 0.6f
                    setOnClickListener { showJob(job) }
                })
            }
        }
        jobs.addListener(update)
        jobs.refresh()
        update()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(list)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Claude Code jobs")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Refresh", null)
            .setOnDismissListener { jobs.removeListener(update) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { jobs.refresh() }  // keeps it open
    }

    private fun showJob(job: org.json.JSONObject) {
        val jobs = com.rigsby.operator.jobs.PhoneJobs
        val builder = AlertDialog.Builder(this)
            .setTitle("Job ${job.optString("id")}")
            .setMessage(jobs.details(job))
            .setPositiveButton("Close", null)
        if (!jobs.isFinished(job)) {
            builder.setNegativeButton("Cancel job") { _, _ ->
                AlertDialog.Builder(this)
                    .setMessage("Cancel this job on ${job.optString("laptop_name")}?")
                    .setPositiveButton("Cancel job") { _, _ -> jobs.cancel(this, job.optString("id")) }
                    .setNegativeButton("Keep it", null)
                    .show()
            }
        }
        builder.show()
    }

    /** A command typed on the phone: the same as saying it, without the speech recognition. */
    private fun typeCommand() {
        val field = android.widget.EditText(this).apply {
            hint = "e.g. order a Coca-Cola can on Blinkit"
            minLines = 2
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Type a command")
            .setView(box)
            .setPositiveButton("Send") { _, _ ->
                com.rigsby.operator.voice.PhoneVoice.send(this, field.text.toString(), spoken = false)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        field.requestFocus()
    }

    /** Rooms with other people's Rigsbys: current and previously connected ones; create, join, leave. */
    private fun viewRooms() {
        val rooms = com.rigsby.operator.rooms.PhoneRooms
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun section(title: String) = TextView(this).apply {
            text = title
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(24), dp(12), dp(24), dp(4))
        }
        fun row(room: org.json.JSONObject, dim: Boolean) = TextView(this).apply {
            text = rooms.row(room)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(24), dp(10), dp(24), dp(10))
            if (dim) alpha = 0.6f
            setOnClickListener { showRoom(room) }
        }
        val update: () -> Unit = {
            list.removeAllViews()
            when {
                rooms.error != null -> list.addView(section(rooms.error!!).apply { typeface = Typeface.DEFAULT })
                !rooms.loaded -> list.addView(section("Asking your laptop…").apply { typeface = Typeface.DEFAULT })
                else -> {
                    list.addView(section("Current"))
                    if (rooms.current.isEmpty()) list.addView(section("Not in any room yet.").apply { typeface = Typeface.DEFAULT })
                    rooms.current.forEach { list.addView(row(it, false)) }
                    if (rooms.previous.isNotEmpty()) list.addView(section("Previously connected"))
                    rooms.previous.forEach { list.addView(row(it, true)) }
                }
            }
        }
        rooms.addListener(update)
        rooms.refresh()
        update()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Rooms")
            .setView(ScrollView(this).apply { addView(list) })
            .setPositiveButton("Close", null)
            .setNegativeButton("Create or join", null)
            .setNeutralButton("Refresh", null)
            .setOnDismissListener { rooms.removeListener(update) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { rooms.refresh() }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { roomForm() }
    }

    private fun showRoom(room: org.json.JSONObject) {
        val rooms = com.rigsby.operator.rooms.PhoneRooms
        val id = room.optString("room")
        val body = TextView(this).apply {
            text = rooms.details(room)
            setTextIsSelectable(true)
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(id)
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Close", null)
        if (room.optBoolean("active")) {
            builder.setNeutralButton("My responsibilities") { _, _ ->
                val field = android.widget.EditText(this).apply { setText(rooms.myResponsibilities(room)) }
                AlertDialog.Builder(this).setTitle("Your responsibilities in $id").setView(field)
                    .setPositiveButton("Save") { _, _ -> rooms.responsibilities(this, id, field.text.toString()) }
                    .setNegativeButton("Cancel", null).show()
            }
            builder.setNegativeButton("Leave") { _, _ ->
                AlertDialog.Builder(this).setMessage("Leave $id? You can join again with its ID and passkey.")
                    .setPositiveButton("Leave") { _, _ -> rooms.leave(this, id) }
                    .setNegativeButton("Stay", null).show()
            }
        }
        builder.show()
    }

    /** Join a room with its ID and passkey, or create one (permanent, or for some hours). */
    private fun roomForm() {
        val rooms = com.rigsby.operator.rooms.PhoneRooms
        val mode = android.widget.RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        val join = android.widget.RadioButton(this).apply { text = "Join"; id = android.view.View.generateViewId() }
        val create = android.widget.RadioButton(this).apply { text = "Create"; id = android.view.View.generateViewId() }
        mode.addView(join)
        mode.addView(create)
        mode.check(join.id)
        val roomId = android.widget.EditText(this).apply { hint = "Room ID, e.g. launch-team"; isSingleLine = true }
        val passkey = android.widget.EditText(this).apply {
            hint = "Passkey (8+ characters)"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val hours = android.widget.EditText(this).apply {
            hint = "Lasts how many hours (empty: permanent)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            visibility = android.view.View.GONE
        }
        val mine = android.widget.EditText(this).apply { hint = "Your responsibilities in the room" }
        mode.setOnCheckedChangeListener { _, checked ->
            hours.visibility = if (checked == create.id) android.view.View.VISIBLE else android.view.View.GONE
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            listOf(mode, roomId, passkey, hours, mine).forEach { addView(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("Create or join a room")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("OK") { _, _ ->
                if (mode.checkedRadioButtonId == create.id) {
                    rooms.create(this, roomId.text.toString(), passkey.text.toString(),
                        hours.text.toString().toDoubleOrNull() ?: 0.0, mine.text.toString())
                } else {
                    rooms.join(this, roomId.text.toString(), passkey.text.toString(), mine.text.toString())
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The phone's copy of the memory, read-only: notes, then recent changes. Edits are made on a laptop. */
    private fun viewMemory() {
        Thread {
            val replica = MemoryReplica.get(this)
            val result = runCatching { MemoryReplica.notesOf(replica.read()) to replica.history() }
            runOnUiThread {
                val text = result.fold(
                    onSuccess = { (notes, history) -> memoryText(notes, history) },
                    onFailure = { e -> "Couldn't read the memory: ${e.message}" },
                )
                val body = TextView(this).apply {
                    this.text = text
                    setTextIsSelectable(true)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setPadding(dp(24), dp(8), dp(24), dp(8))
                }
                AlertDialog.Builder(this)
                    .setTitle("Memory")
                    .setView(ScrollView(this).apply { addView(body) })
                    .setPositiveButton("Close", null)
                    .show()
            }
        }.start()
    }

    private fun memoryText(notes: List<String>, history: List<MemoryReplica.Change>): String = buildString {
        if (notes.isEmpty()) {
            append(
                if (history.isEmpty()) "No memory on this phone yet. It arrives from your laptops while Rigsby runs here."
                else "No notes.",
            )
        } else {
            notes.forEachIndexed { i, note -> append("${i + 1}. $note\n") }
        }
        if (history.isNotEmpty()) {
            append("\nRecent changes\n")
            val format = java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault())
            history.forEach { c ->
                append("${format.format(java.util.Date(c.atMs))}  ${c.device}: ${c.message}\n")
            }
        }
        append("\nRead-only here: change the memory on a laptop (rigsby memory) and it syncs to this phone.")
    }

    private fun signOut() {
        AlertDialog.Builder(this)
            .setTitle("Sign out?")
            .setMessage("This phone's key is deleted and Rigsby stops. Sign in again with an emailed code.")
            .setPositiveButton("Sign out") { _, _ ->
                OperatorService.stop(this)
                pairing.unpair()
                pairingCodeText.text = ""
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askForCode(email: String, error: String?, answers: java.util.concurrent.BlockingQueue<Optional<String>>) {
        val field = android.widget.EditText(this).apply {
            hint = "123456"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("Code from your email")
            .setMessage(error ?: "Sent to $email from no-reply@rigsby.rahulbaradol.in. It expires in 10 minutes.")
            .setView(field)
            .setCancelable(false)
            .setPositiveButton("Sign in") { _, _ -> answers.put(Optional.of(field.text.toString())) }
            .setNegativeButton("Cancel") { _, _ -> answers.put(Optional.empty()) }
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

    private fun refresh() {
        val accessibility = when {
            RigsbyAccessibilityService.instance != null -> "connected"
            RigsbyAccessibilityService.isEnabledInSettings(this) -> "enabled, waiting to connect"
            else -> "OFF: enable it in accessibility settings"
        }
        val now = System.currentTimeMillis()
        val rigsby = if (OperatorService.running) "running for ${span(now - OperatorService.startedAtMs)}" else "stopped"
        val server = when {
            !OperatorService.running -> ServerConfig.displayUrl(this)
            else -> when (ServerLink.state) {
                ServerLink.State.CONNECTED -> "connected to ${ServerConfig.displayUrl(this)}"
                ServerLink.State.CONNECTING -> "connecting to ${ServerConfig.displayUrl(this)}…"
                ServerLink.State.WAITING -> "not connected (${ServerLink.detail}); retrying"
                ServerLink.State.NOT_SET_UP -> ServerLink.detail ?: "not set up"
            }
        }
        val account = pairing.keyId()?.let { id -> "${pairing.email() ?: "signed in"} (fingerprint $id)" }
            ?: "not signed in"
        if (now - memoryCheckedAtMs > 5_000) {
            memoryCheckedAtMs = now
            Thread { memorySummary = runCatching { MemoryReplica.get(this).summary() }.getOrNull() }.start()
        }
        val memory = memorySummary?.let { m ->
            "${m.notes} notes, changed ${ago(m.changedAtMs)}, synced ${ago(m.syncedAtMs)}"
        } ?: "…"
        val last = ago(OperatorLog.lastRequestAtMs.takeIf { it > 0 })
        val pattern = when {
            !unlockStore.isSaved() -> "not set"
            unlockStore.isPaused() -> "PAUSED after a failed unlock; set it again"
            else -> unlockStore.allowedApps().let { apps ->
                if (apps.isEmpty()) "saved (lock screen only)" else "saved (lock screen + ${apps.sorted().joinToString()})"
            }
        }
        statusText.text = "Rigsby: $rigsby\nServer: $server\nAccount: $account\nMemory: $memory\n" +
            "Accessibility: $accessibility\nUnlock pattern: $pattern\nLast command: $last"
        serverButton.text = if (OperatorService.running) "Stop Rigsby" else "Start Rigsby"
        accountButton.text = if (pairing.keyId() == null) "Sign in with email" else "Sign out"
        logText.text = OperatorLog.snapshot().joinToString("\n")
    }

    private fun span(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s >= 86_400 -> "${s / 86_400} d"
            s >= 3_600 -> "${s / 3_600} h"
            s >= 60 -> "${s / 60} min"
            else -> "$s s"
        }
    }

    private fun ago(ms: Long?): String = when {
        ms == null -> "never"
        System.currentTimeMillis() - ms < 60_000 -> "just now"
        else -> "${span(System.currentTimeMillis() - ms)} ago"
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
