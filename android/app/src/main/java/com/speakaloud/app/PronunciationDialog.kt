package com.speakaloud.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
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
    fun show(activity: Activity, rules: SpeechRules, sampleText: String, onSaved: () -> Unit) {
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
        val sample = EditText(activity).apply {
            hint = "Try PBUH, P.B.U.H., or your own text"
            contentDescription = "Pronunciation test text"
            setText(sampleText.take(500))
            minLines = 2
        }
        val preview = label("").apply { contentDescription = "Pronunciation preview" }
        fun readRules(showErrors: Boolean): List<PronunciationRule>? {
            var valid = true
            val result = mutableListOf<PronunciationRule>()
            rows.forEach { row ->
                row.detected.error = null
                val detected = row.detected.text.toString().let { if (row.regex.isChecked) it else it.trim() }
                val spoken = row.spoken.text.toString().trim()
                if (detected.isBlank() && spoken.isEmpty()) return@forEach
                val rule = PronunciationRule(detected, spoken, row.regex.isChecked)
                try {
                    SpeechRules.validate(rule)
                    result += rule
                } catch (error: IllegalArgumentException) {
                    valid = false
                    if (showErrors) row.detected.error = error.message
                }
            }
            return result.takeIf { valid }
        }
        fun updatePreview() {
            val custom = readRules(true)
            preview.setTextColor(if (custom == null) Color.rgb(255, 138, 128) else Color.LTGRAY)
            preview.text = if (custom == null) "Fix the marked Detected text fields to preview or save."
                else rules.apply(sample.text.toString().take(500), custom, defaults.isChecked)
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { updatePreview() }
            override fun afterTextChanged(s: Editable?) = Unit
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
                    updatePreview()
                }.apply {
                    contentDescription = "Remove pronunciation rule"
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            })
            rows += row
            entries.addView(view)
            detected.addTextChangedListener(watcher)
            spoken.addTextChangedListener(watcher)
            regex.setOnCheckedChangeListener { _, _ -> updatePreview() }
            updatePreview()
        }
        val layout = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(label("Your custom rules always run, even with built-ins OFF. They run first, from top to bottom."))
            addView(defaults)
            addView(label("Built-ins add common abbreviation expansions and citation cleanup; this switch never disables your custom rules."))
            addView(label("Regex OFF: full words/phrases, ignoring case. Regex ON: pattern matching, ignoring case. Speak as is plain text in both modes."))
            addView(entries)
            addView(button("Add rule") { addRule() })
            addView(label("Test text"))
            addView(sample)
            addView(label("Will be spoken as"))
            addView(preview)
        }
        sample.addTextChangedListener(watcher)
        defaults.setOnCheckedChangeListener { _, _ -> updatePreview() }
        rules.customRules.ifEmpty { listOf(PronunciationRule("", "")) }.forEach { addRule(it) }
        val dialog = AlertDialog.Builder(activity).setTitle("Pronunciation rules")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                readRules(true)?.let { custom ->
                    rules.save(custom, defaults.isChecked)
                    onSaved()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
        dialog.window?.apply {
            setLayout(minOf(activity.resources.displayMetrics.widthPixels - dp(32), dp(1100)),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }
}
