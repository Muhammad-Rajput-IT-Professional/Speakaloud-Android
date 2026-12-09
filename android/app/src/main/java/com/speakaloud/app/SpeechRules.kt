package com.speakaloud.app

import android.content.Context
import org.json.JSONArray

class SpeechRules(context: Context) {
    private val defaults = JSONArray(context.assets.open("default_rules.json").bufferedReader().use { it.readText() })
    private val preferences = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

    var dictionary: String
        get() = preferences.getString("dictionary", "").orEmpty()
        set(value) {
            ReadingText.parseDictionary(value)
            preferences.edit().putString("dictionary", value).apply()
        }

    var defaultsEnabled: Boolean
        get() = preferences.getBoolean("defaultRules", true)
        set(value) { preferences.edit().putBoolean("defaultRules", value).apply() }

    fun apply(text: String, dictionaryText: String = dictionary, useDefaults: Boolean = defaultsEnabled): String {
        var result = text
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
        return ReadingText.applyDictionary(result, ReadingText.parseDictionary(dictionaryText))
    }
}
