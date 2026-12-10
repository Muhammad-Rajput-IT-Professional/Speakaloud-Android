package com.speakaloud.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.speakaloud.app.speech.VoiceBrowser
import com.speakaloud.app.speech.VoiceChoice
import com.speakaloud.app.speech.VoiceFilter
import com.speakaloud.app.speech.VoiceGender
import com.speakaloud.app.speech.LocalModelInfo

/** Framework-only voice browser. Call on the UI thread with the latest catalog snapshot. */
object VoicePickerDialog {
    interface Actions {
        fun models(callback: (List<LocalModelInfo>) -> Unit)
        fun preview(voice: VoiceChoice, status: (String) -> Unit, finished: () -> Unit)
        fun stopPreview()
        fun delete(voice: VoiceChoice?, completed: (String) -> Unit)
    }

    fun show(
        activity: Activity,
        voices: List<VoiceChoice>,
        selectedId: String?,
        actions: Actions? = null,
        selectedEngine: String? = null,
        onSelect: (VoiceChoice) -> Unit,
    ) {
        val metrics = activity.resources.displayMetrics
        fun dp(value: Int) = (value * metrics.density).toInt()
        val bounds = if (android.os.Build.VERSION.SDK_INT >= 30) {
            activity.windowManager.currentWindowMetrics.bounds
        } else {
            android.graphics.Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        val width = minOf(dp(960), (bounds.width() * 0.94f).toInt())
        val height = minOf(dp(840), (bounds.height() * 0.9f).toInt())
        val wide = width >= dp(600)
        val compact = !wide || height < dp(600)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), 0)
        }
        val search = EditText(activity).apply {
            hint = "Search voices, language or provider"
            contentDescription = "Search voices"
            setSingleLine(true)
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2))
        val filterRow = LinearLayout(activity).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val filterScroll = ScrollView(activity).apply {
            isFillViewport = true
            isScrollbarFadingEnabled = !compact
            addView(filterRow)
        }
        root.addView(filterScroll, if (compact) LinearLayout.LayoutParams(-1, 0, 1f)
            else LinearLayout.LayoutParams(-1, dp(84)))
        val providers = voices.map { it.provider }.distinct().sorted()
        val languages = VoiceBrowser.languages(voices)
        fun selector(label: String, options: List<String>): Spinner {
            val column = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(2), dp(4), dp(2), 0)
            }
            val caption = TextView(activity).apply {
                text = label
                setTypeface(null, Typeface.BOLD)
            }
            val spinner = Spinner(activity).apply {
                contentDescription = label
                minimumHeight = dp(48)
                adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, options).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
            }
            caption.labelFor = View.generateViewId().also { spinner.id = it }
            column.addView(caption)
            column.addView(spinner, LinearLayout.LayoutParams(-1, -2))
            filterRow.addView(column, if (wide) LinearLayout.LayoutParams(0, -2, 1f)
                else LinearLayout.LayoutParams(-1, -2))
            return spinner
        }
        val provider = selector("Engine / provider", listOf("All providers") + providers)
        val language = selector("Language / locale",
            listOf("All languages") + languages.map {
                if (it == "en") "English (all locales)" else VoiceBrowser.languageLabel(it)
            })
        val gender = selector("Gender", listOf("All genders") + VoiceGender.entries.map { it.label })
        val summary = TextView(activity).apply {
            setPadding(dp(4), dp(8), dp(4), dp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(summary)
        val results = ListView(activity).apply {
            contentDescription = "Available voices"
            dividerHeight = dp(1)
        }
        root.addView(results, LinearLayout.LayoutParams(-1, 0, if (compact) 3f else 1f))
        var selected = voices.firstOrNull {
            it.id == selectedId && (selectedEngine == null || it.engine == selectedEngine)
        }
        val adapter = VoiceAdapter(activity, selectedId, selected?.engine)
        results.adapter = adapter
        var models = emptyList<LocalModelInfo>()
        var modelsReady = false
        var testing = false
        var deleting = false
        val management = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val managementScroll = ScrollView(activity).apply {
            isScrollbarFadingEnabled = !compact
            addView(management)
        }
        val details = TextView(activity).apply { setPadding(dp(4), dp(6), dp(4), dp(2)) }
        management.addView(details)
        val feedback = TextView(activity).apply {
            text = "Test uses a short sample at normal speed. Edge previews require internet."
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        if (compact) management.addView(feedback, 0) else management.addView(feedback)
        val buttons = LinearLayout(activity).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val test = Button(activity)
        val delete = Button(activity).apply { text = "Delete voice model" }
        val deleteAll = Button(activity).apply { text = "Delete all local models" }
        if (compact) management.addView(test, 0)
        (if (compact) listOf(delete, deleteAll) else listOf(test, delete, deleteAll)).forEach {
            buttons.addView(it, if (wide) LinearLayout.LayoutParams(0, -2, 1f)
                else LinearLayout.LayoutParams(-1, -2))
        }
        management.addView(buttons)
        root.addView(managementScroll, if (compact) LinearLayout.LayoutParams(-1, 0, 1f)
            else LinearLayout.LayoutParams(-1, -2))
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Choose a voice")
            .setView(root)
            .setNegativeButton("Done", null)
            .create()
        fun updateControls() {
            val model = models.firstOrNull { selected?.id in it.voiceIds }
            details.text = selected?.let { voice ->
                "${voice.label} · " + if (model != null) {
                    "${if (model.installed) "Downloaded" else "Not downloaded"} · " +
                        "${(model.downloadBytes + 999_999) / 1_000_000} MB download" +
                        if (model.voiceIds.size > 1) " · Shared by ${model.voiceIds.size} voices" else ""
                } else if (voice.engine == "edge") "Cloud voice" else "Managed in Android TTS settings"
            } ?: "Select a voice to test or manage it."
            test.text = if (testing) "Stop test" else "Test voice"
            test.isEnabled = actions != null && selected != null && !deleting
            delete.isEnabled = actions != null && model?.installed == true && !deleting
            deleteAll.isEnabled = actions != null && modelsReady && !deleting
            results.isEnabled = !deleting
        }
        fun reloadModels() {
            actions?.models {
                if (dialog.isShowing) {
                    models = it
                    modelsReady = true
                    updateControls()
                }
            }
        }
        fun stopTest() {
            if (testing) actions?.stopPreview()
            testing = false
        }
        fun confirmDelete(voice: VoiceChoice?) {
            val model = models.firstOrNull { voice?.id in it.voiceIds }
            AlertDialog.Builder(activity)
                .setTitle(if (voice == null) "Delete all local models?" else "Delete voice model?")
                .setMessage(if (voice == null)
                    "Remove all downloaded Piper and Kokoro models and their pronunciation data? PDFs, notes and Android voices are kept."
                else if (model != null && model.voiceIds.size > 1)
                    "This download is shared by ${model.voiceIds.size} voices. Deleting it removes offline availability for all of them. The voices remain in the catalog and can be downloaded again."
                else "Remove the downloaded model for ${voice.label}? You can download it again using Test or Read.")
                .setPositiveButton("Delete") { _, _ ->
                    stopTest()
                    deleting = true
                    feedback.text = "Deleting local model${if (voice == null) "s" else ""}…"
                    updateControls()
                    actions?.delete(voice) {
                        if (dialog.isShowing) {
                            deleting = false
                            feedback.text = it
                            reloadModels()
                        }
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        test.setOnClickListener {
            if (testing) {
                stopTest()
                feedback.text = "Preview stopped."
                reloadModels()
                updateControls()
            } else selected?.let { voice ->
                testing = true
                updateControls()
                actions?.preview(voice, { if (dialog.isShowing) feedback.text = it }, {
                    testing = false
                    if (dialog.isShowing) {
                        updateControls()
                        reloadModels()
                    }
                })
            }
        }
        delete.setOnClickListener { selected?.let { confirmDelete(it) } }
        deleteAll.setOnClickListener { confirmDelete(null) }
        fun refresh() {
            val selectedProvider = providers.getOrNull(provider.selectedItemPosition - 1)
            val providerVoices = voices.filter { selectedProvider == null || it.provider == selectedProvider }
            val reportedGender = providerVoices.any { it.gender != VoiceGender.NOT_PROVIDED }
            val chosenGender = VoiceGender.entries.getOrNull(gender.selectedItemPosition - 1)
            val supportedGender = chosenGender?.takeIf { value -> providerVoices.any { it.gender == value } }
            if (chosenGender != null && (!reportedGender || supportedGender == null)) gender.setSelection(0)
            gender.isEnabled = reportedGender
            val groups = VoiceBrowser.groups(voices, VoiceFilter(
                query = search.text.toString(),
                provider = selectedProvider,
                language = languages.getOrNull(language.selectedItemPosition - 1),
                gender = supportedGender.takeIf { reportedGender },
            ))
            adapter.rows = groups.flatMap { group ->
                listOf(VoiceRow("${group.provider} (${group.voices.size})")) +
                    group.voices.map { VoiceRow(it.label, it) }
            }
            val count = groups.sumOf { it.voices.size }
            summary.text = if (count == 0) "No matching voices. Try changing the filters."
                else "$count of ${voices.size} voices · ${groups.size} providers" +
                    if (selectedProvider != null && !reportedGender) "\nGender not reported by $selectedProvider." else ""
            adapter.notifyDataSetChanged()
            results.setSelection(0)
        }
        val selectionListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = refresh()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        listOf(provider, language, gender).forEach { it.onItemSelectedListener = selectionListener }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        results.setOnItemClickListener { _, _, position, _ ->
            adapter.rows.getOrNull(position)?.voice?.let {
                stopTest()
                selected = it
                adapter.selectedId = it.id
                adapter.selectedEngine = it.engine
                adapter.notifyDataSetChanged()
                onSelect(it)
                feedback.text = "Selected ${it.label}."
                updateControls()
            }
        }
        refresh()
        dialog.setOnShowListener {
            dialog.window?.apply {
                setLayout(width, height)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            root.isFocusableInTouchMode = true
            root.requestFocus()
            updateControls()
            reloadModels()
        }
        dialog.setOnDismissListener { stopTest() }
        dialog.show()
    }

    private data class VoiceRow(val title: String, val voice: VoiceChoice? = null)

    private class VoiceAdapter(
        private val activity: Activity, var selectedId: String?, var selectedEngine: String?,
    ) : BaseAdapter() {
        var rows: List<VoiceRow> = emptyList()
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = rows[position].voice != null
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            val voice = row.voice
            val selected = voice != null && voice.id == selectedId && voice.engine == selectedEngine
            val padding = (12 * activity.resources.displayMetrics.density).toInt()
            return ((convertView as? TextView) ?: TextView(activity)).apply {
                setPadding(padding, padding, padding, padding)
                minimumHeight = (48 * activity.resources.displayMetrics.density).toInt()
                gravity = Gravity.CENTER_VERTICAL
                textSize = if (voice == null) 18f else 16f
                setTypeface(null, if (voice == null || selected) Typeface.BOLD else Typeface.NORMAL)
                text = if (voice == null) row.title else
                    "${if (selected) "✓ Selected · " else ""}${voice.label}\n" +
                        "${VoiceBrowser.languageLabel(voice.languageTag)} · ${voice.gender.label}"
                isSelected = selected
                contentDescription = text
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = voice == null
            }
        }
    }
}
