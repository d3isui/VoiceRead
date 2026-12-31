package com.voiceread.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressionTest {
    @Test
    fun `the middle is the model's own setting and the ends stay within what it can do`() {
        assertEquals(0.9f, Expression.temperature(50), 1e-4f)
        assertEquals(0.5f, Expression.temperature(0), 1e-4f)
        assertEquals(1.2f, Expression.temperature(100), 1e-4f)
        var last = 0f
        for (level in 0..100 step 10) {
            val t = Expression.temperature(level)
            assertTrue("rises with the setting", t > last)
            last = t
        }
        assertEquals(1.2f, Expression.temperature(900), 1e-4f)
        assertEquals(0.5f, Expression.temperature(-3), 1e-4f)
    }

    @Test
    fun `settings snap to whole steps`() {
        assertEquals(50, Expression.level(54))
        assertEquals(60, Expression.level(55))
        assertEquals(0, Expression.level(4))
        assertEquals(100, Expression.level(97))
    }

    @Test
    fun `audio made at the usual setting keeps its name, other settings are marked`() {
        assertEquals("", Expression.tag(50))
        assertEquals("_x70", Expression.tag(70))
        assertEquals("_x0", Expression.tag(0))
        assertEquals("_x70", Expression.tagIn("qwen_v2" + Expression.tag(70)))
        assertEquals("", Expression.tagIn("qwen_v2"))
        assertEquals("", Expression.tagIn("pc_v1"))
        assertEquals("", Expression.tagIn("model_xl"))
    }

    @Test
    fun `every setting has a name`() {
        assertEquals("Calm", Expression.label(0))
        assertEquals("Natural", Expression.label(50))
        assertEquals("Dramatic", Expression.label(100))
        assertEquals(setOf("Calm", "Steady", "Natural", "Lively", "Dramatic"), (0..100 step 10).map { Expression.label(it) }.toSet())
    }
}
