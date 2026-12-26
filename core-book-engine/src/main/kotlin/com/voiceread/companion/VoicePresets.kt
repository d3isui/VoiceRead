package com.voiceread.companion

/**
 * English fork: ready-made voice descriptions for "Describe a voice".
 *
 * A preset is only a description: the voice-design model invents a new voice from it each time, so
 * two voices made from the same preset sound alike but are not identical. Once saved, a voice
 * stays exactly as it was made.
 */
data class VoicePreset(val label: String, val gender: String, val description: String)

object VoicePresets {
    val all: List<VoicePreset> = listOf(
        VoicePreset(
            "Woman · American", "FEMALE",
            "A woman in her thirties with a General American accent. Warm, clear, mid-pitched voice. " +
                "Calm, steady audiobook narration with natural expression."
        ),
        VoicePreset(
            "Man · American", "MALE",
            "A man in his forties with a General American accent. Deep, relaxed, friendly baritone. " +
                "Calm, steady audiobook narration with natural expression."
        ),
        VoicePreset(
            "Woman · British", "FEMALE",
            "A woman in her forties with a southern English British accent. Smooth, refined, gentle voice. " +
                "Measured, expressive audiobook narration."
        ),
        VoicePreset(
            "Man · British", "MALE",
            "A man in his fifties with a southern English British accent. Rich, warm baritone with crisp diction. " +
                "Measured, expressive audiobook narration."
        ),
        VoicePreset(
            "Young woman", "FEMALE",
            "A young woman in her early twenties with an American accent. Bright, lively, expressive voice " +
                "with a light, quick delivery."
        ),
        VoicePreset(
            "Young man", "MALE",
            "A young man in his early twenties with an American accent. Light, energetic tenor, casual and friendly."
        ),
        VoicePreset(
            "Older woman", "FEMALE",
            "An elderly woman with a soft, slightly husky, grandmotherly voice, speaking slowly and warmly."
        ),
        VoicePreset(
            "Older man", "MALE",
            "An elderly man with a low, gravelly, kindly voice and a slow, deliberate storytelling pace."
        )
    )

    /**
     * What the new voice says for its reference clip: about a quarter of a minute of ordinary
     * narration with a statement, a question and some feeling in it. Because the exact words are
     * known, "Clone with transcript" works for the voice straight away.
     */
    const val REFERENCE_TEXT =
        "The morning ferry was nearly empty, so I took a seat by the window and watched the harbour slide past. " +
            "Where was I going, exactly? I still wasn't sure. But for the first time in weeks, I felt ready to find out."

    /** A gender for the voice library, guessed from the description's own words. */
    fun guessGender(description: String): String {
        val text = " " + description.lowercase().replace(Regex("[^a-z]+"), " ") + " "
        val female = listOf(" woman ", " female ", " girl ", " lady ", " she ", " her ", " grandmother ", " grandmotherly ", " mother ")
            .any { it in text }
        val male = listOf(" man ", " male ", " boy ", " gentleman ", " he ", " his ", " grandfather ", " grandfatherly ", " father ")
            .any { it in text }
        return when {
            female && !male -> "FEMALE"
            male && !female -> "MALE"
            else -> "NEUTRAL"
        }
    }
}
