package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortLinesTest {
    @Test
    fun `short lines are cloned from the clip alone, whatever the setting`() {
        assertFalse(ShortLines.cloneWithWords("No.", settingOn = true))
        assertFalse(ShortLines.cloneWithWords("  \"Is it always like this?\"  ", settingOn = true))
        assertTrue(ShortLines.cloneWithWords("He shrugged, and went back to his newspaper.", settingOn = true))
        assertFalse(ShortLines.cloneWithWords("He shrugged, and went back to his newspaper.", settingOn = false))
    }

    @Test
    fun `the lines a phone returned as a frame or two are too short, and real readings are not`() {
        // what a Pixel returned with the words: characters, seconds
        for ((text, seconds) in listOf("Thirteen char" to 0.1, "Seven c" to 0.1, "Ten chars." to 0.1, "Sixteen chars ok" to 0.3, "Twenty-two characters." to 0.2)) {
            assertTrue("$text in $seconds s", ShortLines.tooShortToBe(text, seconds))
        }
        // and from the clip alone, and whole lines
        assertFalse(ShortLines.tooShortToBe("Nope.", 0.6))
        assertFalse(ShortLines.tooShortToBe("Thirteen char", 1.4))
        assertFalse(ShortLines.tooShortToBe("No.", 0.25))
        assertFalse(ShortLines.tooShortToBe("He shrugged, and went back to his newspaper.", 2.9))
        // nothing to say is never too short
        assertFalse(ShortLines.tooShortToBe("...", 0.0))
        assertEquals(0.24, ShortLines.floorSeconds("No."), 0.0001)
        assertEquals(0.64, ShortLines.floorSeconds("She said nothing at all."), 0.0001)
    }
}
