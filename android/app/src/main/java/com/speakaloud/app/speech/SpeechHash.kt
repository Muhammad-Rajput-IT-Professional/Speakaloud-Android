package com.speakaloud.app.speech

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
