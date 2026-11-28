package com.rigsby.operator.jobs

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Claude Code jobs: hand a prompt to one of your laptops that has Claude Code, now or at a time, and
 * follow it. The jobs live on the laptops (PhoneJobs); this screen shows the server's latest report.
 */
class JobsActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var list: LinearLayout
    private val onChange: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
    }

    override fun onResume() {
        super.onResume()
        PhoneJobs.addListener(onChange)
        PhoneJobs.refresh(this)
        render()
    }

    override fun onPause() {
        PhoneJobs.removeListener(onChange)
        super.onPause()
    }

    private fun buildLayout(): View {
        val pad = dp(20)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        column.addView(TextView(this).apply {
            text = "Claude Code jobs"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
        })
        column.addView(TextView(this).apply {
            text = "They run on your laptops that have Claude Code, while Rigsby runs there."
            setPadding(0, dp(4), 0, dp(8))
        })
        statusText = TextView(this).apply { setPadding(0, dp(4), 0, dp(8)) }
        column.addView(statusText)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(button("New job") { newJob() })
        buttons.addView(button("Refresh") { PhoneJobs.refresh(this) })
        column.addView(buttons)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        column.addView(list)
        return ScrollView(this).apply {
            addView(column)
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

    private fun render() {
        val laptops = PhoneJobs.laptops
        statusText.text = buildString {
            when {
                PhoneJobs.waiting -> append("Asking your laptops…\n")
                PhoneJobs.updatedAtMs == 0L && PhoneJobs.error == null -> append("…\n")
            }
            PhoneJobs.error?.let { append("$it\n") }
            if (PhoneJobs.updatedAtMs > 0 && laptops.isEmpty()) append("No laptop is online.\n")
            laptops.forEach { lap ->
                val mark = if (lap.optBoolean("available")) "takes jobs" else "no jobs: ${lap.optString("reason")}"
                append("${lap.optString("name")}: $mark\n")
            }
        }.trimEnd()
        list.removeAllViews()
        val jobs = PhoneJobs.jobs
        if (jobs.isEmpty() && PhoneJobs.updatedAtMs > 0) {
            list.addView(TextView(this).apply { text = "No jobs on the laptops online." })
        }
        jobs.forEach { job ->
            list.addView(TextView(this).apply {
                text = "${statusText(job)} · ${job.optString("laptop_name")}\n${PhoneJobs.summary(job, 80)}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { showJob(job.optString("id")) }
            })
        }
    }

    private fun statusText(job: JSONObject): String {
        val now = System.currentTimeMillis()
        return when (val status = job.optString("status")) {
            "queued" -> {
                val at = (job.optDouble("run_at", 0.0) * 1000).toLong()
                if (at > now) "at ${time(at)}" else "queued"
            }
            "running" -> "running"
            else -> "$status ${time((job.optDouble("finished_at", 0.0) * 1000).toLong())}"
        }
    }

    private fun showJob(id: String) {
        val job = PhoneJobs.jobs.firstOrNull { it.optString("id") == id } ?: return
        val text = buildString {
            append("${statusText(job)} on ${job.optString("laptop_name")}\n")
            append("From ${job.optString("created_by").ifEmpty { "?" }}, in ${job.optString("folder")}\n\n")
            append(job.optString("prompt"))
            job.optString("progress").takeIf { it.isNotEmpty() && job.optString("status") == "running" }
                ?.let { append("\n\nNow: $it") }
            job.optString("error").takeIf { it.isNotEmpty() }?.let { append("\n\nError: $it") }
            job.optString("result").takeIf { it.isNotEmpty() }?.let { append("\n\n$it") }
            if (job.optInt("turns") > 0) append("\n\n${job.optInt("turns")} turns, \$${"%.2f".format(job.optDouble("cost_usd", 0.0))}")
        }
        val body = TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Job $id")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Close", null)
        if (job.optString("status") !in PhoneJobs.FINISHED) {
            dialog.setNegativeButton("Cancel job") { _, _ -> PhoneJobs.cancel(this, id) }
        }
        dialog.show()
    }

    private fun newJob() {
        val able = PhoneJobs.laptops.filter { it.optBoolean("available") }.map { it.optString("name") }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val prompt = EditText(this).apply {
            hint = "What should Claude Code do?"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
        }
        form.addView(prompt)
        val laptop = Spinner(this).apply {
            adapter = ArrayAdapter(this@JobsActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Any laptop with Claude Code") + able)
        }
        form.addView(label("Laptop"))
        form.addView(laptop)
        val folder = EditText(this).apply {
            hint = "~ (the laptop's home folder)"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        form.addView(label("Folder on that laptop"))
        form.addView(folder)
        var runAtMs = 0L
        val whenChoices = listOf("Now", "In 1 hour", "In 3 hours", "At a time…")
        val whenSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@JobsActivity, android.R.layout.simple_spinner_dropdown_item, whenChoices)
        }
        val whenText = TextView(this)
        whenSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val now = System.currentTimeMillis()
                when (position) {
                    0 -> runAtMs = 0
                    1 -> runAtMs = now + 3_600_000
                    2 -> runAtMs = now + 3 * 3_600_000
                    3 -> {
                        val c = Calendar.getInstance()
                        TimePickerDialog(this@JobsActivity, { _, hour, minute ->
                            val at = Calendar.getInstance().apply {
                                set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0)
                                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
                            }
                            runAtMs = at.timeInMillis
                            whenText.text = "Runs at ${time(runAtMs)}"
                        }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
                    }
                }
                whenText.text = if (runAtMs == 0L) "" else "Runs at ${time(runAtMs)}"
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        form.addView(label("When"))
        form.addView(whenSpinner)
        form.addView(whenText)
        AlertDialog.Builder(this)
            .setTitle("New job")
            .setMessage(if (able.isEmpty()) "No laptop online takes jobs right now; the server will say why." else null)
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Hand it over") { _, _ ->
                val chosen = laptop.selectedItemPosition.let { if (it <= 0) "" else able[it - 1] }
                PhoneJobs.create(this, prompt.text.toString().trim(), chosen, folder.text.toString().trim(), runAtMs)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun time(ms: Long): String {
        if (ms <= 0) return ""
        val today = Calendar.getInstance()
        val at = Calendar.getInstance().apply { timeInMillis = ms }
        val sameDay = today.get(Calendar.YEAR) == at.get(Calendar.YEAR) &&
            today.get(Calendar.DAY_OF_YEAR) == at.get(Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "d MMM, HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(12), 0, 0)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
