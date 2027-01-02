package com.voiceread.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineLoadTest {
    private val perf = "PromptBuild 3.1 ms; Prefill 391.0 ms; TalkerDecode 2861.6 ms (36 frames, 79.49 ms/frame)"

    @Test
    fun `a line made with the app on screen`() {
        val raw = "$perf; Load cores=4.62 threads=5 speed=83 pushed=118 group=top-app allowed=5"
        assertEquals(
            "4.6 of its 5 threads running at a time, cores at 83% of top speed, pushed off a core 118 times a second, " +
                "system group top-app, 5 cores allowed",
            EngineLoad.describe(raw)
        )
    }

    @Test
    fun `the group changing while the line was made, and a warm phone`() {
        val raw = "$perf; Load cores=1.90 threads=5 speed=-1 pushed=2400 group=top-app>background allowed=2"
        assertEquals(
            "1.9 of its 5 threads running at a time, pushed off a core 2400 times a second, " +
                "system group top-app then background, 2 cores allowed, phone heat moderate",
            EngineLoad.describe(raw, EngineLoad.heatName(2))
        )
    }

    @Test
    fun `an engine that reports no load says nothing`() {
        assertNull(EngineLoad.describe(perf))
        assertNull(EngineLoad.heatName(0))
    }
}
