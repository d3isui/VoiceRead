package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechCaseTest {
    private fun said(text: String) = SpeechCase.forSpeech(text)

    @Test
    fun `speech printed in capitals is said in ordinary letters`() {
        assertEquals("I am not late.", said("I AM NOT LATE."))
        assertEquals("There is no hurry. There is only me.", said("THERE IS NO HURRY. THERE IS ONLY ME."))
        assertEquals("It is not my clock,", said("IT IS NOT MY CLOCK,"))
        assertEquals("But I'm told it matters, and I don't doubt it.", said("BUT I'M TOLD IT MATTERS, AND I DON’T DOUBT IT.".replace('’', '\'')))
        assertEquals("So do I,", said("SO DO I,"))
        assertEquals("Well-known facts!", said("WELL-KNOWN FACTS!"))
    }

    @Test
    fun `one word that is all that is said`() {
        assertEquals("Yes.", said("YES."))
        assertEquals("No.", said("NO."))
        assertEquals("Squeak.", said("SQUEAK."))
        assertEquals("TV.", said("TV."))
    }

    @Test
    fun `initials inside a sentence are left alone`() {
        assertEquals("He worked for NASA and watched the BBC.", said("He worked for NASA and watched the BBC."))
        assertEquals("She was SO tired.", said("She was SO tired."))
        assertEquals("“I am Anna,” she said.", said("“I am Anna,” she said."))
    }

    @Test
    fun `a stressed phrase inside a sentence is lowered without a capital`() {
        assertEquals("She was not going back there, not ever.", said("She was NOT GOING BACK there, not ever."))
        assertEquals("The morning was cold.", said("THE MORNING WAS cold."))
    }

    @Test
    fun `ordinary text comes back untouched`() {
        val plain = "Rain had found the hole in the roof again. I said nothing; Anna O'Brien didn't either."
        assertEquals(plain, said(plain))
        assertEquals("", said(""))
        assertEquals("…", said("…"))
    }
}
