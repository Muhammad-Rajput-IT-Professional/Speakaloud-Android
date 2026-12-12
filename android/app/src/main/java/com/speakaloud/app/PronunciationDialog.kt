package com.speakaloud.app

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object PronunciationDialog {
    interface Actions {
        fun preview(text: String, status: (String) -> Unit, finished: () -> Unit)
        fun stopPreview()
    }

    fun show(activity: Activity, rules: SpeechRules, actions: Actions, onSaved: () -> Unit) {
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun label(value: String) = TextView(activity).apply { text = value; textSize = 14f }
        fun button(value: String, action: () -> Unit) = Button(activity).apply {
            text = value
            isAllCaps = false
            setOnClickListener { action() }
        }
        data class Row(val view: LinearLayout, val detected: EditText, val spoken: EditText, val regex: CheckBox)
        val rows = mutableListOf<Row>()
        val entries = column()
        val defaults = CheckBox(activity).apply {
            text = "Also apply built-in rules (optional)"
            isChecked = rules.defaultsEnabled
        }
        var tester: AlertDialog? = null
        fun readRule(row: Row): PronunciationRule? {
            row.detected.error = null
            val detected = row.detected.text.toString().let { if (row.regex.isChecked) it else it.trim() }
            val rule = PronunciationRule(detected, row.spoken.text.toString().trim(), row.regex.isChecked)
            return try {
                SpeechRules.validate(rule)
                rule
            } catch (error: IllegalArgumentException) {
                row.detected.error = error.message
                null
            }
        }
        fun readRules(): List<PronunciationRule>? {
            var valid = true
            val result = mutableListOf<PronunciationRule>()
            rows.forEach { row ->
                row.detected.error = null
                if (row.detected.text.isBlank() && row.spoken.text.isBlank()) return@forEach
                val rule = readRule(row)
                if (rule == null) valid = false else result += rule
            }
            return result.takeIf { valid }
        }
        fun testRule(row: Row) {
            val rule = readRule(row) ?: return
            tester?.dismiss()
            val sample = EditText(activity).apply {
                hint = "Type or paste text to test this rule"
                contentDescription = "Pronunciation test text"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
            }
            val preview = label("").apply { contentDescription = "Pronunciation preview" }
            val status = label("Enter text to test this rule.").apply {
                contentDescription = "Pronunciation test status"
            }
            val dialog = AlertDialog.Builder(activity).setTitle("Test pronunciation rule")
                .setView(ScrollView(activity).apply {
                    addView(column().apply {
                        setPadding(dp(16), dp(8), dp(16), dp(8))
                        addView(label("Only this draft rule is applied. Built-ins and other rules are OFF."))
                        addView(sample)
                        addView(label("Will be spoken as"))
                        addView(preview)
                        addView(status)
                    })
                })
                .setPositiveButton("Play", null)
                .setNegativeButton("Back", null)
                .create()
            var active = true
            var playing = false
            var generation = 0L
            fun updateButton() {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                    text = if (playing) "Stop" else "Play"
                    isEnabled = active && dialog.isShowing && preview.text.isNotBlank()
                }
            }
            fun stop() {
                generation++
                playing = false
                actions.stopPreview()
                updateButton()
            }
            fun resultStatus() = when {
                sample.text.isBlank() -> "Enter text to test this rule."
                preview.text.isBlank() -> "Silent / skipped: nothing will be spoken."
                else -> "Ready to play."
            }
            sample.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                    stop()
                }
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    preview.text = if (s.isNullOrBlank()) "" else rules.apply(s.toString(), listOf(rule), false)
                    status.text = resultStatus()
                    updateButton()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            fun closeTester() {
                if (!active) return
                active = false
                stop()
                if (tester === dialog) tester = null
            }
            dialog.setOnDismissListener { closeTester() }
            dialog.setOnShowListener {
                updateButton()
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                    closeTester()
                    dialog.dismiss()
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (playing) {
                        stop()
                        status.text = resultStatus()
                    } else if (active && preview.text.isNotBlank()) {
                        val request = ++generation
                        playing = true
                        status.text = "Preparing audio…"
                        updateButton()
                        actions.preview(preview.text.toString(), { message ->
                            activity.runOnUiThread {
                                if (active && dialog.isShowing && playing && generation == request) {
                                    status.text = message
                                }
                            }
                        }, {
                            activity.runOnUiThread {
                                if (active && dialog.isShowing && playing && generation == request) {
                                    generation++
                                    playing = false
                                    status.text = resultStatus()
                                    updateButton()
                                }
                            }
                        })
                    }
                }
            }
            tester = dialog
            dialog.show()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        fun addRule(rule: PronunciationRule = PronunciationRule("", "")) {
            val detected = EditText(activity).apply {
                hint = "PBUH"
                contentDescription = "Detected text"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(rule.detected)
                minLines = 1
                maxLines = 3
            }
            val spoken = EditText(activity).apply {
                hint = "Peace Be Upon Him"
                contentDescription = "Speak as"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                setText(rule.spoken)
                minLines = 1
                maxLines = 3
            }
            val regex = CheckBox(activity).apply {
                text = "Regex"
                contentDescription = "Use regex for this detected text"
                isChecked = rule.regex
            }
            val view = column().apply { setPadding(0, dp(8), 0, dp(8)) }
            val row = Row(view, detected, spoken, regex)
            view.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(column().apply {
                    addView(label("Detected text"))
                    addView(detected)
                    addView(regex)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(column().apply {
                    setPadding(dp(12), 0, 0, 0)
                    addView(label("Speak as"))
                    addView(spoken)
                    addView(label("Empty = skip this match"))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button("X") {
                    rows.remove(row)
                    entries.removeView(view)
                }.apply {
                    contentDescription = "Remove pronunciation rule"
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            })
            view.addView(button("Test") { testRule(row) })
            rows += row
            entries.addView(view)
        }
        val layout = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(label("Your custom rules always run, even with built-ins OFF. They run first, from top to bottom."))
            addView(defaults)
            addView(label("Built-ins add common abbreviation expansions and citation cleanup; this switch never disables your custom rules."))
            addView(label("Regex OFF: full words/phrases, ignoring case. Regex ON: pattern matching, ignoring case. Speak as is plain text in both modes."))
            addView(entries)
            addView(button("Add rule") { addRule() })
        }
        rules.customRules.ifEmpty { listOf(PronunciationRule("", "")) }.forEach { addRule(it) }
        val dialog = AlertDialog.Builder(activity).setTitle("Pronunciation rules")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                readRules()?.let { custom ->
                    rules.save(custom, defaults.isChecked)
                    onSaved()
                    dialog.dismiss()
                }
            }
        }
        dialog.setOnDismissListener { tester?.dismiss() }
        dialog.show()
        dialog.window?.apply {
            setLayout(minOf(activity.resources.displayMetrics.widthPixels - dp(32), dp(1100)),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }
}
