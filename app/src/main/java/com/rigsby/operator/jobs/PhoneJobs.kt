package com.rigsby.operator.jobs

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rigsby.operator.server.OperatorLog
import org.json.JSONObject

/**
 * Claude Code jobs, as the phone hears of them. Jobs are started by voice (voice/PhoneVoice.kt) or on a
 * laptop and run on a laptop with Claude Code; the phone keeps none. The server passes each change on as
 * /jobs/changed, and the phone says when a job ends.
 */
object PhoneJobs {
    private val FINISHED = setOf("done", "failed", "cancelled", "interrupted")
    private val main = Handler(Looper.getMainLooper())
    private val announced = LinkedHashSet<String>()

    @Synchronized
    fun changed(context: Context, job: JSONObject) {
        val id = job.optString("id")
        val status = job.optString("status")
        if (status !in FINISHED || !announced.add("$id:$status")) return
        while (announced.size > 200) announced.remove(announced.first())
        val laptop = job.optString("laptop_name")
        OperatorLog.add("Job $id $status on $laptop")
        val app = context.applicationContext
        val message = "Claude Code job $status on $laptop: ${summary(job.optString("prompt"))}"
        main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }

    private fun summary(prompt: String, width: Int = 50): String {
        val line = prompt.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.length <= width) line else line.take(width - 1) + "…"
    }
}
