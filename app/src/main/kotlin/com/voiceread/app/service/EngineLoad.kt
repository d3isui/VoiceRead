package com.voiceread.app.service

import java.util.Locale
import kotlin.math.roundToInt

/**
 * English fork: how the phone treated the speech engine while one line was made, for the speed log.
 *
 * The engine's threads work in step: every one of them has to finish its share of a step before any
 * goes on. So what matters is not only how fast the cores are but whether all the threads had a core
 * at the same moment. The engine reports, with its timings, how many of its threads were running on
 * average, how fast its cores were clocked, how often the system took a core away from one of its
 * threads, which group the system had put it in (an app on screen is in "top-app"; other groups may
 * be kept to fewer or slower cores) and the fewest cores it was allowed. This turns that report into
 * words.
 */
object EngineLoad {
    private val FIELD = Regex("""(\w+)=([^\s;]+)""")

    /** [raw] is the engine's timing text for the line; [heat] is the phone's own word for how hot it is, if it says. */
    fun describe(raw: String, heat: String? = null): String? {
        val load = raw.split("; ").lastOrNull { it.startsWith("Load ") } ?: return null
        val field = FIELD.findAll(load).associate { it.groupValues[1] to it.groupValues[2] }
        val parts = mutableListOf<String>()
        val running = field["cores"]?.toFloatOrNull()
        val threads = field["threads"]?.toIntOrNull()
        if (running != null && threads != null && running > 0f) {
            parts += "${String.format(Locale.US, "%.1f", running)} of its $threads threads running at a time"
        }
        field["speed"]?.toIntOrNull()?.takeIf { it >= 0 }?.let { parts += "cores at $it% of top speed" }
        field["pushed"]?.toFloatOrNull()?.let { parts += "pushed off a core ${it.roundToInt()} times a second" }
        field["group"]?.takeIf { it != "?" }?.let { parts += "system group ${it.replace(">", " then ")}" }
        field["allowed"]?.toIntOrNull()?.takeIf { it > 0 }?.let { parts += "$it cores allowed" }
        heat?.let { parts += "phone heat $it" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /** Android's thermal status as a word; nothing when the phone is not warm. */
    fun heatName(status: Int): String? = when (status) {
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        6 -> "shutdown"
        else -> null
    }
}
