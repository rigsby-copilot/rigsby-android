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
 * Claude Code jobs, as the phone sees them. Jobs run on a laptop with Claude Code; the phone keeps none.
 * [refresh] nudges the server ("jobs"), which answers with /jobs/state: the whole list your laptops share
 * (each job says which device triggered it and which laptop runs it; a laptop that is offline shows its
 * last known state). Each change arrives as /jobs/changed, and the phone says when a job ends.
 *
 * Jobs are started by a command, spoken or typed ("…on office mac" picks the laptop); this list is for
 * viewing them, and cancelling one ([cancel]): the action waits in [outbox], the phone nudges the server
 * ("job_action"), the server fetches it with the sealed /jobs/outbox command, does it, and answers with
 * /jobs/result.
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

    private val outbox = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)

    fun addListener(listener: () -> Unit) = listeners.add(listener)

    fun cancel(context: Context, id: String): Boolean =
        act(context, JSONObject().put("action", "cancel").put("id", id), "Cancelling…")

    private fun act(context: Context, action: JSONObject, saying: String): Boolean {
        val app = context.applicationContext
        outbox.set(action)
        if (OperatorService.link?.nudge("job_action") != true) {
            outbox.set(null)
            toast(app, if (OperatorService.link == null) "Start Rigsby first." else "Not connected to the server.")
            return false
        }
        toast(app, saying)
        return true
    }

    /** The server collecting the action (once). */
    fun takeOutbox(): JSONObject = outbox.getAndSet(null) ?: JSONObject()

    fun result(context: Context, body: JSONObject) {
        val message = body.optString("message").ifEmpty { if (body.optBoolean("ok")) "Done." else "That didn't work." }
        OperatorLog.add(if (body.optBoolean("ok")) "Job: $message" else "Job not done: $message")
        toast(context.applicationContext, message)
    }

    private fun toast(app: Context, message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }

    fun isFinished(job: JSONObject) = job.optString("status") in FINISHED

    /** One job, for its own dialog. */
    fun details(job: JSONObject): String = buildString {
        append("${job.optString("prompt")}\n\n")
        append("Status: ${statusText(job)}\n")
        append("Runs on: ${ranOn(job)}\n")
        append("Triggered by: ${job.optString("created_by").ifEmpty { "?" }}\n")
        job.optString("folder").takeIf { it.isNotEmpty() }?.let { append("Folder: $it\n") }
        job.optString("repeat").takeIf { it.isNotEmpty() }?.let { append("Repeats: $it\n") }
        append("Job id: ${job.optString("id")}\n")
        if (job.optString("status") == "running") job.optString("progress").takeIf { it.isNotEmpty() }?.let { append("\nNow: $it\n") }
        job.optString("error").takeIf { it.isNotEmpty() }?.let { append("\nError: $it\n") }
        job.optString("result").takeIf { it.isNotEmpty() }?.let { append("\n$it\n") }
    }

    /** One line per job for the list: what, its status, where it runs and who triggered it. */
    fun row(job: JSONObject): String =
        "${summary(job.optString("prompt"), 60)}\n${statusText(job)} · on ${ranOn(job)} · from ${job.optString("created_by").ifEmpty { "?" }}"

    private fun ranOn(job: JSONObject): String =
        job.optString("laptop_name").ifEmpty { "a laptop" } + if (job.has("laptop_online") && !job.optBoolean("laptop_online")) " (offline)" else ""

    private fun statusText(job: JSONObject): String = when (val status = job.optString("status")) {
        "queued" -> (job.optDouble("run_at", 0.0) * 1000).toLong().let { if (it > System.currentTimeMillis()) "scheduled ${time(it)}" else "next up" }
        "running" -> "running"
        else -> "$status ${time((job.optDouble("finished_at", 0.0) * 1000).toLong())}"
    }
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    private const val ANSWER_TIMEOUT_MS = 45_000L
    private var asking = 0

    /** Ask the server for the job list; false (with [error] set) if it can't be asked. If no answer
     *  comes within [ANSWER_TIMEOUT_MS], [error] says so instead of "Asking your laptops…" forever. */
    fun refresh(): Boolean {
        val asked = OperatorService.link?.nudge("jobs") == true
        if (!asked) {
            error = if (OperatorService.link == null) "Start Rigsby to see your jobs." else "Not connected to the server."
            notifyListeners()
            return false
        }
        val ask = synchronized(this) { ++asking }
        main.postDelayed({
            val stillWaiting = synchronized(this) { ask == asking }
            if (stillWaiting) {
                error = "The server didn't answer with the job list. Is it up to date? (on the server: git pull, then python3 install.py server)"
                notifyListeners()
            }
        }, ANSWER_TIMEOUT_MS)
        return true
    }

    fun state(body: JSONObject) {
        synchronized(this) { asking++ }   // answered: the pending timeout no longer applies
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
        toast(app, "Claude Code job $status on $laptop: ${summary(job.optString("prompt"))}")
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
