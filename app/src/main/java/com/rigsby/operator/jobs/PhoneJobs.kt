package com.rigsby.operator.jobs

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Claude Code jobs, as the phone sees them. Jobs are started by voice (voice/PhoneVoice.kt) or on a laptop
 * and run on a laptop with Claude Code; the phone keeps none and only shows them. [refresh] nudges the
 * server ("jobs"), which answers with /jobs/state: the jobs on every laptop online. Each change arrives as
 * /jobs/changed, and the phone says when a job ends.
 */
object PhoneJobs {
    private val FINISHED = setOf("done", "failed", "cancelled", "interrupted")
    private val main = Handler(Looper.getMainLooper())
    private val announced = LinkedHashSet<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** The last list the server sent (kept in memory only, for the screen). */
    @Volatile var jobs: List<JSONObject> = emptyList()
        private set
    @Volatile var laptops: List<JSONObject> = emptyList()
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var loaded = false
        private set

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    /** Ask the server for the jobs on every laptop online; false (with [error] set) if it can't be asked. */
    fun refresh(): Boolean {
        val asked = OperatorService.link?.nudge("jobs") == true
        if (!asked) {
            error = if (OperatorService.link == null) "Start Rigsby to see your jobs." else "Not connected to the server."
            notifyListeners()
        }
        return asked
    }

    fun state(body: JSONObject) {
        jobs = list(body.optJSONArray("jobs"))
        laptops = list(body.optJSONArray("laptops"))
        error = body.optString("error").ifEmpty { null }
        loaded = true
        notifyListeners()
    }

    @Synchronized
    fun changed(context: Context, job: JSONObject) {
        val id = job.optString("id")
        val before = jobs.indexOfFirst { it.optString("id") == id }
        jobs = if (before < 0) listOf(job) + jobs else jobs.toMutableList().also { it[before] = job }
        notifyListeners()
        val status = job.optString("status")
        if (status !in FINISHED || !announced.add("$id:$status")) return
        while (announced.size > 200) announced.remove(announced.first())
        val laptop = job.optString("laptop_name")
        OperatorLog.add("Job $id $status on $laptop")
        val app = context.applicationContext
        val message = "Claude Code job $status on $laptop: ${summary(job.optString("prompt"))}"
        main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }

    /** The jobs as text for the read-only view: laptops, then scheduled and running, then finished. */
    fun describe(): String = buildString {
        error?.let { append("$it\n\n") }
        if (!loaded) {
            if (error == null) append("Asking your laptops…")
            return@buildString
        }
        if (laptops.isEmpty()) append("No laptop is online. Jobs on laptops that are offline show when they are back.\n")
        laptops.forEach { lap ->
            val mark = if (lap.optBoolean("available")) "takes jobs" else "no jobs: ${lap.optString("reason")}"
            append("${lap.optString("name")}: $mark\n")
        }
        val (active, finished) = jobs.partition { it.optString("status") !in FINISHED }
        append("\nScheduled and running\n")
        if (active.isEmpty()) append("Nothing.\n")
        active.forEach { append(line(it)) }
        append("\nFinished\n")
        if (finished.isEmpty()) append("Nothing on the laptops online.\n")
        finished.take(20).forEach { append(line(it)) }
        append("\nRead-only here. Ask Rigsby by voice to start or cancel a job.")
    }

    private fun line(job: JSONObject): String = buildString {
        val status = job.optString("status")
        val at = when (status) {
            "queued" -> (job.optDouble("run_at", 0.0) * 1000).toLong().let { if (it > System.currentTimeMillis()) "at ${time(it)}" else "next up" }
            "running" -> "running"
            else -> "$status ${time((job.optDouble("finished_at", 0.0) * 1000).toLong())}"
        }
        append("• ${summary(job.optString("prompt"), 70)}\n")
        append("   $at · ${job.optString("laptop_name")} · ${job.optString("folder")}\n")
        if (status == "running") job.optString("progress").takeIf { it.isNotEmpty() }?.let { append("   now: ${summary(it, 70)}\n") }
        job.optString("error").takeIf { it.isNotEmpty() }?.let { append("   error: ${summary(it, 120)}\n") }
        if (status == "done") job.optString("result").takeIf { it.isNotEmpty() }?.let { append("   ${summary(it, 160)}\n") }
    }

    private fun time(ms: Long): String {
        if (ms <= 0) return ""
        val today = Calendar.getInstance()
        val at = Calendar.getInstance().apply { timeInMillis = ms }
        val sameDay = today.get(Calendar.YEAR) == at.get(Calendar.YEAR) &&
            today.get(Calendar.DAY_OF_YEAR) == at.get(Calendar.DAY_OF_YEAR)
        return SimpleDateFormat(if (sameDay) "HH:mm" else "d MMM, HH:mm", Locale.getDefault()).format(Date(ms))
    }

    private fun notifyListeners() {
        main.post { listeners.forEach { runCatching { it() } } }
    }

    private fun list(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

    private fun summary(text: String, width: Int = 50): String {
        val line = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.length <= width) line else line.take(width - 1) + "…"
    }
}
