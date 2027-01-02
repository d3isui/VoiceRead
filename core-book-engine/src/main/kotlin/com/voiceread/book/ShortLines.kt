package com.voiceread.book

/**
 * English fork: very short lines ("No.", "What?", a name called out).
 *
 * A voice can be cloned two ways: from a clip and the words spoken in it, which follows the clip
 * most closely, or from the clip alone. Cloning with the words, the model often ends a very short
 * line at once: measured on a phone, lines of 7 to 24 characters came back as 80 to 320 ms of
 * sound, which is no speech, while lines of 40 characters and more were whole, and the same short
 * lines cloned from the clip alone came out at a believable length. So short lines are cloned from
 * the clip alone whatever the setting says, and a saved line that is too short to be its text is
 * not used.
 */
object ShortLines {
    /** Lines with fewer characters than this are cloned from the clip alone. */
    const val CLIP_ONLY_BELOW_CHARS = 40

    /** Whether this line is cloned from the clip and its words. [settingOn] is the "Clone with transcript" switch. */
    fun cloneWithWords(text: String, settingOn: Boolean): Boolean = settingOn && text.trim().length >= CLIP_ONLY_BELOW_CHARS

    /**
     * The shortest this text can be when spoken, in seconds: 0.4 frames of 80 ms for each letter or
     * digit and three frames at least. Ordinary speech is about one frame a letter. The engine keeps
     * to the same floor (min-frames.h), so sound under it was made before the engine did.
     */
    fun floorSeconds(text: String): Double {
        val spoken = text.count { it.isLetterOrDigit() }
        if (spoken == 0) return 0.0
        return maxOf(3, (spoken * 2 + 4) / 5).coerceAtMost(400) * 0.08
    }

    /** Sound this short cannot be the text. */
    fun tooShortToBe(text: String, seconds: Double): Boolean = seconds < floorSeconds(text) - 0.02
}
