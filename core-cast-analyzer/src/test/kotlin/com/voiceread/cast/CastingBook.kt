package com.voiceread.cast

/**
 * A short story written for the voice-casting tests. Four people speak: three are described in
 * ways that should shape a voice, the fourth (Wren) is not described at all.
 */
object CastingBook {
    val chapters: List<String> = listOf(
        """
        The ferry put Wren ashore at dusk, with one bag and the letter.
        Aunt Odile was waiting at the end of the pier, a small, white-haired woman wrapped in two shawls. “You are late,” said Aunt Odile. Her voice was thin and papery, and she spoke as if each word cost her a coin.
        “The boat was late,” said Wren.
        “The boat is always late. You might have written.” Aunt Odile turned and started up the hill without waiting. She was past eighty, and she climbed it faster than Wren did.
        “I did write,” said Wren.
        “Then you wrote too slowly,” said Aunt Odile.
        A boy came pelting down the path and nearly ran into them both. “Is that her? Is that the cousin?” cried Tobias, in a high, piping voice that carried halfway across the harbour. He was nine years old and had lost both front teeth.
        “Tobias, do not shout,” said Aunt Odile.
        “I'm not shouting, I'm asking!” said Tobias.
        “It is her,” said Wren. “Hello.”
        “Can you row? Can you swim? Have you ever seen a seal?” said Tobias, all in one breath.
        “Yes, yes, and no,” said Wren.
        """,
        """
        Captain Marsh ran the harbour, and most of the island with it. He was a broad man of fifty with a grey beard, and when he laughed the windows of the chandlery shook.
        “So you're the niece,” boomed Captain Marsh. His voice was deep and rolling, the voice of a man used to being heard over an engine. “Welcome to the edge of the map.”
        “Thank you,” said Wren.
        “She can row,” said Tobias. “She told me.”
        “Can she now.” Captain Marsh looked Wren over, slowly. “We'll see about that on Thursday. Tide's at six. Don't be late; Odile will tell you I can't abide it.”
        “I have told her nothing about you,” said Aunt Odile, in her dry whisper of a voice. “There is little enough to tell.”
        Captain Marsh roared with laughter. “Forty years,” he rumbled, “and she still won't say a kind word to me.”
        “Forty-one,” said Aunt Odile.
        “Are you two going to argue again?” said Tobias. “Because I want to show her the seals.”
        “Go on, then,” said Captain Marsh. “Mind the weed on the steps.”
        “I always mind it!” said Tobias, already running.
        “He never minds it,” said Aunt Odile.
        “I'll watch him,” said Wren, and went after the boy.
        """
    ).map { it.trimIndent().trim() }

    /**
     * A second story, kept apart: the director's instructions are never adjusted to it, so what it
     * says here shows how it does on a book it was not tuned on. This one names an accent.
     */
    val heldOut: List<String> = listOf(
        """
        The night clinic had three staff and one working kettle.
        Dr. Okafor had run it for eleven years. She was sixty-two, grey at the temples, and she had never once been seen to hurry. “Sit,” said Dr. Okafor. Her voice was a low, unhurried contralto, and the Lagos in it had not faded in thirty years abroad. “Tell me from the beginning.”
        “It's my arm,” said Pim. His voice cracked on the second word and he went red. He was fifteen and had grown four inches since the spring.
        “I can see that it is your arm,” said Dr. Okafor. “How did it happen?”
        “I fell off the roof,” said Pim.
        “Whose roof?”
        “Ours. I was fixing the aerial,” said Pim, in a voice that slid from a squeak to a croak and back again.
        Mr. Vane put his head round the door. He was a thin man of thirty or so, and he talked the way he walked, in quick, clipped steps. “Two more in the waiting room, the printer's jammed, and someone has taken my pen,” said Mr. Vane, all through his nose.
        “Thank you, Mr. Vane,” said Dr. Okafor.
        “It was a good pen,” said Mr. Vane.
        “I am sure it was,” said Dr. Okafor.
        “Is he always like that?” said Pim.
        “Always,” said Dr. Okafor. “Hold still.”
        “Ow,” said Pim.
        “Nobody ever brings the pens back,” said Mr. Vane, and shut the door.
        """
    ).map { it.trimIndent().trim() }

    fun notes(story: List<String>): Map<String, VoiceCasting.Notes> {
        val cast = FastCastScanner.scanChapters(story.size) { story[it] }.characters
        val collector = VoiceCasting.Collector(cast)
        for (chapter in story) collector.add(FastCastScanner.parseChapterScript(paragraphs(chapter), cast, FastCastScanner.MAX_TOP_NAMED))
        return collector.notes().mapKeys { (id, _) -> cast.first { it.id == id }.canonicalName }
    }

    fun paragraphs(chapter: String): List<String> = chapter.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** The cast the fast scanner finds, and each chapter's lines with all named characters voiced. */
    fun scan(): Pair<List<CharacterProfile>, List<List<ScriptLine>>> {
        val cast = FastCastScanner.scanChapters(chapters.size) { chapters[it] }.characters
        return cast to chapters.map { FastCastScanner.parseChapterScript(paragraphs(it), cast, FastCastScanner.MAX_TOP_NAMED) }
    }

    fun notes(): Map<String, VoiceCasting.Notes> {
        val (cast, scripts) = scan()
        val collector = VoiceCasting.Collector(cast)
        scripts.forEach(collector::add)
        return collector.notes().mapKeys { (id, _) -> cast.first { it.id == id }.canonicalName }
    }
}
