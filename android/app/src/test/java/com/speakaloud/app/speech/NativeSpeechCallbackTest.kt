package com.speakaloud.app.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeSpeechCallbackTest {
    @Test fun jniCanFindConcreteFloatArrayInvokeMethodAndObserveCancellation() {
        val session = SpeechSession()
        val callback = nativeSpeechCallback(session)
        val invoke = callback.javaClass.getMethod("invoke", FloatArray::class.java)
        assertEquals(java.lang.Integer::class.java, invoke.returnType)
        assertEquals(1, invoke.invoke(callback, floatArrayOf(0.1f)))
        session.cancelNetwork()
        assertEquals(0, invoke.invoke(callback, floatArrayOf(0.1f)))
    }
}
