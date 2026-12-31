package com.voiceread.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRulesTest {
    @Test
    fun `a call stops reading, and reading goes on after it`() {
        val rules = FocusRules()
        assertTrue(rules.taken(forGood = false, reading = true))
        assertTrue(rules.back())
        // only once
        assertFalse(rules.back())
    }

    @Test
    fun `another player stops reading for good`() {
        val rules = FocusRules()
        assertTrue(rules.taken(forGood = true, reading = true))
        assertFalse(rules.back())
    }

    @Test
    fun `a call that turns into something lasting does not start reading again`() {
        val rules = FocusRules()
        assertTrue(rules.taken(forGood = false, reading = true))
        assertFalse("already stopped", rules.taken(forGood = true, reading = false))
        assertFalse(rules.back())
    }

    @Test
    fun `reading the listener stopped themselves stays stopped`() {
        val rules = FocusRules()
        assertTrue(rules.taken(forGood = false, reading = true))
        rules.settledByListener()
        assertFalse(rules.back())
        // and the sound coming and going while nothing is read starts nothing
        assertFalse(rules.taken(forGood = false, reading = false))
        assertFalse(rules.back())
    }
}
