package com.speakaloud.app.speech

internal object SpeechLookahead {
    data class Page(val bufferedMillis: Long, val canGenerate: Boolean, val playingMillis: Long = 0)

    fun next(pages: List<Page>): Int? {
        // Protect current playback first, then seed both upcoming pages before filling deeper.
        for (budgets in listOf(longArrayOf(30_000, 12_000, 8_000), longArrayOf(90_000, 60_000, 30_000))) {
            pages.take(3).forEachIndexed { index, page ->
                if (page.canGenerate && page.bufferedMillis + page.playingMillis < budgets[index]) return index
            }
        }
        return null
    }
}
