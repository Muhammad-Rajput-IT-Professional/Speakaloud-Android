package com.speakaloud.app.speech

// sherpa JNI looks up invoke(float[]): Integer directly; a Kotlin 2 indy lambda lacks that method.
internal fun nativeSpeechCallback(session: SpeechSession): (FloatArray) -> Int =
    object : (FloatArray) -> Int {
        override fun invoke(samples: FloatArray): Int = if (session.cancelled.get()) 0 else 1
    }
