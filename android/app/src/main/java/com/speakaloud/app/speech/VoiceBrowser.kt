package com.speakaloud.app.speech

import java.util.Locale

enum class VoiceGender(val label: String) {
    FEMALE("Female"), MALE("Male"), NOT_PROVIDED("Not provided");

    companion object {
        fun fromCatalog(value: String): VoiceGender =
            entries.firstOrNull { it != NOT_PROVIDED && it.label.equals(value.trim(), true) }
                ?: NOT_PROVIDED
    }
}

fun voiceProviderLabel(engine: String, installedLabel: String? = null): String = when (engine) {
    "edge" -> "Edge"
    "kokoro" -> "Kokoro"
    "piper" -> "Piper"
    "android:com.google.android.tts" -> "Google"
    "android:com.samsung.SMT", "android:com.samsung.SMT.lang" -> "Samsung"
    else -> installedLabel?.trim()?.takeIf { it.isNotEmpty() } ?: engine.removePrefix("android:")
}

data class VoiceFilter(
    val query: String = "",
    val provider: String? = null,
    /** A language (en) matches every region; a locale (en-US) matches only that locale. */
    val language: String? = null,
    val gender: VoiceGender? = null,
)

data class VoiceGroup(val provider: String, val voices: List<VoiceChoice>)

object VoiceBrowser {
    fun languageLabel(tag: String?): String {
        if (tag.isNullOrBlank()) return "Not provided"
        val normalized = tag.replace('_', '-')
        val locale = Locale.forLanguageTag(normalized)
        if (locale.language.isBlank() || locale.language == "und") return "Not provided"
        return "${locale.getDisplayName(Locale.ENGLISH)} · ${locale.toLanguageTag()}"
    }

    fun languages(voices: List<VoiceChoice>): List<String> = voices
        .mapNotNull { it.languageTag?.replace('_', '-')?.takeIf(String::isNotBlank) }
        .flatMap { listOf(Locale.forLanguageTag(it).language, Locale.forLanguageTag(it).toLanguageTag()) }
        .filter { it.isNotBlank() && it != "und" }
        .distinct().sortedWith(compareBy<String> {
            when {
                it == "en" -> 0
                it.startsWith("en-") -> 1
                else -> 2
            }
        }.thenBy { Locale.forLanguageTag(it).getDisplayName(Locale.ENGLISH) }.thenBy { it })

    fun groups(voices: List<VoiceChoice>, filter: VoiceFilter = VoiceFilter()): List<VoiceGroup> {
        val query = filter.query.trim()
        val filtered = voices.filter { voice ->
            val tag = voice.languageTag?.replace('_', '-').orEmpty()
            (filter.provider == null || voice.provider == filter.provider) &&
                (filter.gender == null || voice.gender == filter.gender) &&
                (filter.language == null || tag.equals(filter.language, true) ||
                    ('-' !in filter.language && tag.startsWith("${filter.language}-", true))) &&
                (query.isEmpty() || listOf(voice.label, voice.id, voice.engine, voice.provider,
                    languageLabel(voice.languageTag), voice.gender.label)
                    .any { it.contains(query, ignoreCase = true) })
        }
        val order = listOf("Edge", "Google", "Samsung", "Kokoro", "Piper")
        return filtered.groupBy { it.provider }.map { (provider, choices) ->
            VoiceGroup(provider, choices.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }))
        }.sortedWith(compareBy<VoiceGroup> {
            order.indexOf(it.provider).takeIf { index -> index >= 0 } ?: order.size
        }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.provider })
    }
}
