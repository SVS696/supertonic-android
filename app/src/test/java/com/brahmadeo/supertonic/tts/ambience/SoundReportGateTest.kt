package com.brahmadeo.supertonic.tts.ambience

import org.junit.Assert.assertEquals
import org.junit.Test

class SoundReportGateTest {
    @Test fun timeoutSurvivesDestroyAndLateReports() {
        val gate = SoundReportGate()
        val sent = mutableListOf<String>()
        gate.send(true) { sent += "progress" }
        gate.send(false) { sent += "timeout" }
        gate.send(false) { sent += "destroy" }
        gate.send(true) { sent += "progress" }
        gate.send(false) { sent += "completed" }
        assertEquals(listOf("progress", "timeout"), sent)
    }

    @Test fun stopAndCompletionAreNotReclassifiedAsTimeout() {
        for (result in listOf("stopped", "completed")) {
            val gate = SoundReportGate()
            val sent = mutableListOf<String>()
            gate.send(false) { sent += result }
            gate.send(false) { sent += "timeout" }
            assertEquals(listOf(result), sent)
        }
    }
}
