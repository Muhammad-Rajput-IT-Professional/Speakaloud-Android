package com.speakaloud.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class PronunciationRule(val detected: String, val spoken: String, val regex: Boolean = false)

class SpeechRules(context: Context) {
    private val defaults = JSONArray(context.assets.open("default_rules.json").bufferedReader().use { it.readText() })
    private val preferences = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

    var customRules: List<PronunciationRule>
        get() {
            val stored = preferences.getString("customPronunciations", null)
                ?: return ReadingText.parseDictionary(preferences.getString("dictionary", "").orEmpty())
                    .map { PronunciationRule(it.first, it.second) }
            val array = JSONArray(stored)
            return (0 until array.length()).map { index ->
                val rule = array.getJSONObject(index)
                PronunciationRule(rule.getString("detected"), rule.getString("spoken"), rule.optBoolean("regex"))
            }
        }
        set(value) {
            save(value, defaultsEnabled)
        }

    var defaultsEnabled: Boolean
        get() = preferences.getBoolean("defaultRules", true)
        set(value) { preferences.edit().putBoolean("defaultRules", value).apply() }

    fun save(custom: List<PronunciationRule>, useDefaults: Boolean) {
        custom.forEach(::validate)
        val array = JSONArray()
        custom.forEach { rule ->
            array.put(JSONObject().put("detected", rule.detected).put("spoken", rule.spoken).put("regex", rule.regex))
        }
        preferences.edit().putString("customPronunciations", array.toString())
            .putBoolean("defaultRules", useDefaults).remove("dictionary").apply()
    }

    fun apply(
        text: String, custom: List<PronunciationRule> = customRules, useDefaults: Boolean = defaultsEnabled,
    ): String {
        var result = text
        custom.forEach { rule -> result = pattern(rule).replace(result) { rule.spoken } }
        if (useDefaults) {
            for (i in 0 until defaults.length()) {
                val rule = defaults.getJSONObject(i)
                if (!rule.optBoolean("enabled", true)) continue
                var pattern = rule.getString("pattern")
                if (rule.optString("type") == "dictionary") {
                    pattern = Regex.escape(pattern)
                    if (rule.optBoolean("match_whole_word")) pattern = "\\b$pattern\\b"
                }
                val options = if (rule.optBoolean("case_sensitive")) emptySet() else setOf(RegexOption.IGNORE_CASE)
                result = Regex(pattern, options).replace(result) { rule.optString("replacement") }
            }
        }
        return result.replace(Regex("\\s+"), " ").trim()
    }

    companion object {
        fun validate(rule: PronunciationRule) { pattern(rule) }

        private fun pattern(rule: PronunciationRule): Regex {
            require(rule.detected.isNotBlank()) { "Enter text or a pattern to detect." }
            val expression = if (rule.regex) rule.detected
                else "(?<![\\p{L}\\p{N}_])${Regex.escape(rule.detected)}(?![\\p{L}\\p{N}_])"
            return try {
                Regex(expression, RegexOption.IGNORE_CASE)
            } catch (error: java.util.regex.PatternSyntaxException) {
                throw IllegalArgumentException("Invalid regex: ${error.description}", error)
            }
        }
    }
}
