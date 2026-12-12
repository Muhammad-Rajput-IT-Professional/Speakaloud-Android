package com.speakaloud.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class PronunciationRule(val detected: String, val spoken: String, val regex: Boolean = false)

class SpeechRules(context: Context) {
    data class SpokenText(val text: String, val starts: IntArray, val ends: IntArray) {
        fun offsetAt(sourceOffset: Int): Int = if (sourceOffset <= 0) 0 else
            ends.indexOfFirst { it > sourceOffset }.let { if (it < 0) text.length else it }

        fun sourceRange(start: Int, end: Int): IntRange? =
            if (start in starts.indices && end in start + 1..ends.size) starts[start] until ends[end - 1]
            else null
    }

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
    ): String = transform(text, custom, useDefaults).text

    fun transform(
        text: String, custom: List<PronunciationRule> = customRules, useDefaults: Boolean = defaultsEnabled,
    ): SpokenText {
        var result = text
        var starts = text.indices.toList()
        var ends = text.indices.map { it + 1 }
        fun replace(pattern: Regex, replacement: String) {
            if (!pattern.containsMatchIn(result)) return
            val output = StringBuilder()
            val nextStarts = mutableListOf<Int>()
            val nextEnds = mutableListOf<Int>()
            var cursor = 0
            fun copy(end: Int) {
                output.append(result, cursor, end)
                nextStarts.addAll(starts.subList(cursor, end))
                nextEnds.addAll(ends.subList(cursor, end))
                cursor = end
            }
            pattern.findAll(result).forEach { match ->
                copy(match.range.first)
                val start = starts.getOrElse(cursor) { text.length }
                val end = if (match.value.isEmpty()) start else ends[match.range.last]
                output.append(replacement)
                repeat(replacement.length) { nextStarts += start; nextEnds += end }
                cursor = match.range.first + match.value.length
            }
            copy(result.length)
            result = output.toString()
            starts = nextStarts
            ends = nextEnds
        }
        custom.forEach { rule -> replace(pattern(rule), rule.spoken) }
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
                replace(Regex(pattern, options), rule.optString("replacement"))
            }
        }
        replace(Regex("\\s+"), " ")
        val first = result.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: result.length
        val last = result.indexOfLast { !it.isWhitespace() }.let { maxOf(first, it + 1) }
        return SpokenText(result.substring(first, last), starts.subList(first, last).toIntArray(),
            ends.subList(first, last).toIntArray())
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
