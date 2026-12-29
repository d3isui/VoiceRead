package com.voiceread.cast

/**
 * Short scenes written for these tests, with the true speaker of every quotation marked in braces
 * right after it. They are chosen for what trips up a scanner that follows "said Anna" patterns:
 * long exchanges with no attribution, people being addressed by name, a narrator who speaks, people
 * called by more than one name, and quotation marks around words nobody is saying.
 */
object DirectorScenes {
    class Scene(
        val name: String,
        marked: String,
        /** m or f for each speaker, as a reader of the scene would know it. */
        val genders: Map<String, VoiceGender>,
        val alsoCalled: Map<String, List<String>> = emptyMap()
    ) {
        private val mark = Regex("""\{([^}]+)\}""")

        /** The scene as a reader sees it. */
        val text: String = mark.replace(marked.trim(), "")

        /** Who says each quotation, in order. */
        val speakers: List<String> = mark.findAll(marked).map { it.groupValues[1] }.toList()

        val paragraphs: List<String> get() = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

        /** True when [answer] names the same person as [truth]. */
        fun matches(answer: String, truth: String): Boolean {
            fun norm(s: String) = s.trim().lowercase().replace(".", "")
            val a = norm(answer)
            return a == norm(truth) || alsoCalled[truth].orEmpty().any { norm(it) == a }
        }
    }

    /** Who a line ended up with, as a name: the character, the person behind a shared voice, or the narrator. */
    fun speakerOf(line: ScriptLine): String = when {
        line.characterId == FastCastScanner.ID_NARRATOR -> PcDirector.NARRATOR
        line.characterName.startsWith("Other ") && line.characterName.endsWith(")") -> line.characterName.substringAfter('(').dropLast(1)
        else -> line.characterName
    }

    /** The first line of every quotation of a chapter, in order. */
    fun quotations(script: List<ScriptLine>): List<ScriptLine> {
        val out = ArrayList<ScriptLine>()
        var previous: ScriptLine? = null
        for (line in script) {
            val p = previous
            if (line.isDialogue && (p == null || !p.isDialogue || p.paragraphIndex != line.paragraphIndex)) out.add(line)
            previous = line
        }
        return out
    }

    /** How many of a scene's quotations ended up with their true speaker. */
    fun score(scene: Scene, script: List<ScriptLine>): Int =
        quotations(script).withIndex().count { (i, line) -> i < scene.speakers.size && scene.matches(speakerOf(line), scene.speakers[i]) }

    val scenes = listOf(
        Scene(
            "two people, almost no attribution",
            """
Priya found her brother on the roof, where he went when he did not want to be found.
“You missed dinner,”{Priya} said Priya.
“I wasn't hungry.”{Dev}
“Mum made the lentils.”{Priya}
“I know. I could smell them from here.”{Dev}
“So you were hungry.”{Priya}
Dev pulled his knees up and said nothing for a while. The streetlights came on, one after another, all the way down to the station.
“Is this about the letter?”{Priya}
“There is no letter.”{Dev}
“Dev.”{Priya}
“Fine. There is a letter.”{Dev} He took it out of his jacket and held it over the edge of the roof, as if he might let go. “They want me to start in September.”{Dev}
“That's good. Isn't that good?”{Priya}
“It's in Glasgow, Priya.”{Dev}
She sat down next to him. “Then we'll buy you a coat.”{Priya}
""",
            mapOf("Priya" to VoiceGender.FEMALE, "Dev" to VoiceGender.MALE)
        ),
        Scene(
            "three people, speakers shown by what they do",
            """
The three of them had been at the kitchen table since noon, and the map was losing.
Halloran smoothed it flat with both hands. “We go in through the loading dock. Tess, you said the cameras don't cover it.”{Halloran}
“I said they didn't cover it in March.”{Tess} Tess did not look up from her phone.
“It's April.”{Halloran}
“Exactly my point.”{Tess}
Old Bram, who had not spoken in an hour, set down his tea. “In my day we'd have just asked the night guard.”{Bram}
“Asked him what, Bram?”{Halloran}
“To look the other way. Cost you a bottle of something.”{Bram}
Tess finally put the phone down. “And if he says no, he's seen all three of our faces.”{Tess}
“He never said no.”{Bram}
Halloran rubbed his eyes. “Nobody is bribing anybody. Tess, can you find out about the cameras or not?”{Halloran}
“By tonight.”{Tess}
“Then we wait for tonight.”{Halloran} He folded the map. Bram reached for the biscuits and looked, to no one's surprise, entirely unconvinced.
“A bottle of something,”{Bram} the old man said again, mostly to his tea.
""",
            mapOf("Halloran" to VoiceGender.MALE, "Tess" to VoiceGender.FEMALE, "Bram" to VoiceGender.MALE),
            mapOf("Bram" to listOf("Old Bram", "the old man"))
        ),
        Scene(
            "the narrator speaks",
            """
I had been in the shop eleven minutes when the woman behind the counter decided I was not going to buy anything.
“Can I help you find something?”{Mrs. Adeyemi} she asked, in the voice people use for that.
“I'm looking for a clock,”{Narrator} I said.
“We have clocks.”{Mrs. Adeyemi} She gestured at a wall of them, all showing slightly different times.
“A particular one. It would have come in last week. Brass, about so high, with a crack across the glass.”{Narrator}
Her face did something careful. “And you are?”{Mrs. Adeyemi}
“It was my grandfather's.”{Narrator}
“That isn't what I asked.”{Mrs. Adeyemi}
I told her my name. She wrote it on the back of a receipt, slowly, and I understood that I was being given time to leave.
“Mrs. Adeyemi,”{Narrator} I said, reading it off the licence framed behind her, “I only want to know who sold it to you.”{Narrator}
“Then you had better sit down,”{Mrs. Adeyemi} said Mrs. Adeyemi, “because it was not sold.”{Mrs. Adeyemi}
""",
            mapOf("Mrs. Adeyemi" to VoiceGender.FEMALE),
            mapOf("Mrs. Adeyemi" to listOf("Adeyemi", "the woman", "the woman behind the counter", "the shopkeeper"), "Narrator" to listOf("I", "the narrator"))
        ),
        Scene(
            "more than one name for a person, and a stranger",
            """
Dr. Ngozi Okafor had been awake for thirty-one hours and intended to be awake for at least two more.
“Doctor, you need to see this,”{Samuel} said Samuel, the night porter, from the door of the ward.
“Is anyone dying?”{Ngozi Okafor}
“No, ma'am.”{Samuel}
“Then it can wait until I have finished this chart.”{Ngozi Okafor}
Samuel shifted his weight. He was a tall young man who apologised to doors. “There's a soldier at the gate asking for you by name.”{Samuel}
Ngozi put down her pen.
At the gate the soldier was younger than Samuel, and trying hard not to look it. “Dr. Okafor?”{the soldier}
“That depends who is asking.”{Ngozi Okafor}
“Colonel Baptiste sends his compliments, and a car.”{the soldier}
“The colonel can send whatever he likes. I have forty patients.”{Ngozi Okafor}
“He said you would say that.”{the soldier} The boy held out an envelope. “He said to give you this if you did.”{the soldier}
She read it under the gate lamp. Samuel, who had followed at a distance, saw her shoulders change.
“Samuel,”{Ngozi Okafor} she said, without turning round, “wake Sister Agnes. Tell her she has the ward.”{Ngozi Okafor}
“Yes, Doctor.”{Samuel}
""",
            mapOf("Ngozi Okafor" to VoiceGender.FEMALE, "Samuel" to VoiceGender.MALE, "the soldier" to VoiceGender.MALE),
            mapOf(
                "Ngozi Okafor" to listOf("Dr. Ngozi Okafor", "Dr. Okafor", "Ngozi", "Okafor", "Doctor", "the doctor"),
                "Samuel" to listOf("the night porter", "the porter"),
                "the soldier" to listOf("soldier", "the boy", "a soldier", "the young soldier")
            )
        ),
        Scene(
            "quotation marks around words nobody is saying",
            """
The sign over the door said “Rooms”{Narrator} and nothing else, which Marta took as a kind of honesty.
Inside, a boy of about twelve was minding the desk. “Mum's out,”{the boy} he said.
“When is she back?”{Marta}
“She said ‘soon’, but she always says that.”{the boy}
Marta set her bag down. The guidebook had called the place “characterful”{Narrator}, and for once the guidebook had not lied.
“Do you have a room for two nights?”{Marta}
“We've got the blue one.”{the boy}
“What's wrong with the blue one?”{Marta}
“Nothing,”{the boy} said the boy, too quickly.
""",
            mapOf("the boy" to VoiceGender.MALE, "Marta" to VoiceGender.FEMALE),
            mapOf("the boy" to listOf("boy", "a boy"))
        )
    )

    /**
     * Two more scenes, written after the director's instructions were settled and never used to
     * adjust them. The scenes above are the ones the instructions were tuned on, so a score on these
     * is the more honest one.
     */
    val heldOut = listOf(
        Scene(
            "held out: four people at dinner",
            """
Dinner at the Marlowes' was served at seven, whether or not anyone was ready for it.
“You're late,”{Aunt Clem} Aunt Clem said, as Rufus slid into his chair.
“The train was late. I was merely on it.”{Rufus}
“Excuses are for tradesmen.”{Aunt Clem} She rang the little bell beside her plate. “Imogen, tell the kitchen we can begin.”{Aunt Clem}
Imogen did not get up. “They can hear the bell, Aunt.”{Imogen}
“I asked you to tell them.”{Aunt Clem}
“And I'm telling you they can hear it.”{Imogen}
Mr. Pell, who had come about the roof and somehow been made to stay, cleared his throat. “It is a very fine bell,”{Mr. Pell} he offered.
Nobody answered him. Rufus poured himself some water and, after a moment, poured some for the guest as well.
“Thank you.”{Mr. Pell}
“Don't thank me yet. You haven't tasted the soup.”{Rufus}
“Rufus!”{Aunt Clem}
“He ought to be warned, Aunt Clem. It's only fair.”{Rufus}
Imogen laughed into her napkin. “Last week it was grey.”{Imogen}
“It was mushroom,”{Aunt Clem} said her aunt, with dignity.
""",
            mapOf("Aunt Clem" to VoiceGender.FEMALE, "Rufus" to VoiceGender.MALE, "Imogen" to VoiceGender.FEMALE, "Mr. Pell" to VoiceGender.MALE),
            mapOf("Aunt Clem" to listOf("Clem", "Aunt", "her aunt", "the aunt"), "Mr. Pell" to listOf("Pell", "the guest"))
        ),
        Scene(
            "held out: two sisters, so \"she\" settles nothing",
            """
The kettle had boiled twice before either of them spoke.
“You told her,”{Hester} Hester said. It was not a question.
Joan kept her eyes on the cups. “I told her some of it.”{Joan}
“Which some?”{Hester}
“The part about the house. Not the rest.”{Joan}
“The house is the rest, Joan.”{Hester}
“It isn't, and you know it isn't.”{Joan} She put a cup down in front of her sister, harder than she meant to. “Drink that.”{Joan}
“I don't want tea.”{Hester}
“Nobody wants tea. It's what there is.”{Joan}
Hester turned the cup round by its handle, once, twice. “What did she say?”{Hester}
“She said she'd think about it.”{Joan}
“That's what she said about Father's watch, and look where that went.”{Hester}
""",
            mapOf("Hester" to VoiceGender.FEMALE, "Joan" to VoiceGender.FEMALE)
        )
    )

    /**
     * One character who speaks in capitals with no quotation marks, the way some books set a voice
     * apart. Not used to adjust the director's instructions; reported as it comes.
     */
    val capitals = listOf(
        Scene(
            "capitals: a voice without quotation marks",
            """
The lamp-room was empty when Hester came up, or she thought it was.
YOU ARE EARLY,{Dusk} said Dusk, from the place where the shadows were thickest.
“I couldn't sleep,”{Hester} said Hester. “Who's there?”{Hester}
A FRIEND OF THE HOUSE.{Dusk}
“The house hasn't any friends.”{Hester}
IT HAS ONE.{Dusk} There was a pause. I HAVE BEEN COMING HERE LONGER THAN THE LAMP.{Dusk}
Old Marsh put his head through the hatch. “Who are you talking to, girl?”{Old Marsh}
“Nobody,”{Hester} said Hester.
THAT IS VERY NEARLY TRUE,{Dusk} said Dusk, AND KIND OF YOU.{Dusk}
“Then come down. The kettle's on.”{Old Marsh}
“In a minute.”{Hester}
HE CANNOT HEAR ME.{Dusk}
“I'd worked that out,”{Hester} said Hester.
""",
            mapOf("Hester" to VoiceGender.FEMALE, "Old Marsh" to VoiceGender.MALE, "Dusk" to VoiceGender.MALE)
        )
    )
}
