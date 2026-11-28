package com.rigsby.operator.jobs

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rigsby.operator.server.OperatorLog
import com.rigsby.operator.server.OperatorService
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Claude Code jobs from the phone (server/rigsby_server/jobs.py). The phone holds no jobs: they run on
 * your laptops that have Claude Code, and the server passes their reports on. Like the shared clipboard,
 * the phone keeps what it wants in [outbox] and nudges the server ("jobs"), which fetches it with a
 * sealed /jobs/outbox command and answers with /jobs/state; changes arrive as /jobs/changed.
 *
 * [jobs] and [laptops] are only the last copy the server sent, kept in memory to show on screen.
 */
object PhoneJobs {
    const val MAX_PROMPT = 20_000

    private val outbox = AtomicReference<JSONObject?>(null)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var jobs: List<JSONObject> = emptyList()
        private set
    @Volatile var laptops: List<JSONObject> = emptyList()
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var updatedAtMs: Long = 0
        private set
    @Volatile var waiting = false
        private set

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    /** Ask the server for the jobs on the laptops online. */
    fun refresh(context: Context): Boolean = send(context, JSONObject().put("action", "list"), quiet = true)

    /** Hand a prompt to a laptop with Claude Code. [laptop] "" = any; [runAtMs] 0 = now. */
    fun create(context: Context, prompt: String, laptop: String, folder: String, runAtMs: Long): Boolean {
        val problem = when {
            prompt.isBlank() -> "What should Claude Code do?"
            prompt.length > MAX_PROMPT -> "The prompt is ${prompt.length} characters; a job takes up to $MAX_PROMPT."
            else -> null
        }
        if (problem != null) {
            toast(context.applicationContext, problem)
            return false
        }
        return send(
            context,
            JSONObject().put("action", "create").put("prompt", prompt).put("laptop", laptop).put("folder", folder)
                .put("run_at", runAtMs / 1000.0),
        )
    }

    fun cancel(context: Context, id: String): Boolean = send(context, JSONObject().put("action", "cancel").put("id", id))

    private fun send(context: Context, want: JSONObject, quiet: Boolean = false): Boolean {
        val app = context.applicationContext
        if (OperatorService.link == null) {
            if (!quiet) toast(app, "Start Rigsby first.")
            error = "Start Rigsby to see your jobs."
            changed()
            return false
        }
        outbox.set(want)
        if (OperatorService.link?.nudge("jobs") != true) {
            outbox.set(null)
            if (!quiet) toast(app, "Rigsby isn't connected to the server right now.")
            error = "Not connected to the server."
            changed()
            return false
        }
        waiting = true
        changed()
        return true
    }

    /** The server collecting what [send] queued (once). Nothing queued = just the list. */
    fun takeOutbox(): JSONObject = outbox.getAndSet(null) ?: JSONObject().put("action", "list")

    /** The server's answer: every job on the laptops online, the laptops, and what happened. */
    fun state(context: Context, body: JSONObject) {
        jobs = list(body.optJSONArray("jobs"))
        laptops = list(body.optJSONArray("laptops"))
        error = body.optString("error").ifEmpty { null }
        updatedAtMs = System.currentTimeMillis()
        waiting = false
        val app = context.applicationContext
        body.optJSONObject("created")?.let { job ->
            OperatorLog.add("Job ${job.optString("id")} handed to ${job.optString("laptop_name")}")
            toast(app, "Job handed to ${job.optString("laptop_name")}.")
        }
        body.optJSONObject("cancelled")?.let { job -> toast(app, "Job ${job.optString("id")}: ${job.optString("status")}.") }
        error?.let { toast(app, it) }
        changed()
    }

    /** One job changed on a laptop. */
    fun changed(context: Context, job: JSONObject) {
        val id = job.optString("id")
        val before = jobs.firstOrNull { it.optString("id") == id }
        jobs = if (before == null) listOf(job) + jobs else jobs.map { if (it.optString("id") == id) job else it }
        val status = job.optString("status")
        if (status in FINISHED && before?.optString("status") != status) {
            OperatorLog.add("Job $id $status on ${job.optString("laptop_name")}")
            if (job.optString("created_by") == "phone") {
                toast(context.applicationContext, "Job $status on ${job.optString("laptop_name")}: ${summary(job, 40)}")
            }
        }
        changed()
    }

    private fun changed() {
        main.post { listeners.forEach { runCatching { it() } } }
    }

    private fun list(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

    val FINISHED = setOf("done", "failed", "cancelled", "interrupted")

    fun summary(job: JSONObject, width: Int = 60): String {
        val line = job.optString("prompt").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.length <= width) line else line.take(width - 1) + "…"
    }

    private fun toast(app: Context, message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }
}
