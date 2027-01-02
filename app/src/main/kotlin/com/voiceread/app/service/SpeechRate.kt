package com.voiceread.app.service

import android.content.Context
import com.voiceread.book.SpeechRateMeter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * English fork: how fast the voices speak on this phone, in characters a second, for the
 * listening-time estimate. Learned from each line as it is made (see [SpeechRateMeter]) and kept
 * between runs of the app.
 */
object SpeechRate {
    private const val PREFS = "voiceread_speech_rate"
    private const val SAVE_EVERY = 20

    @Volatile private var appContext: Context? = null
    private var meter = SpeechRateMeter()
    private var unsaved = 0

    private val _rate = MutableStateFlow(meter.rate)
    val rate: StateFlow<Float> = _rate.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            meter = SpeechRateMeter(prefs.getFloat("chars", 0f).toDouble(), prefs.getFloat("seconds", 0f).toDouble())
            _rate.value = meter.rate
        }
    }

    /** One line made at normal speed: its length in characters and in seconds of sound. */
    fun learn(chars: Int, seconds: Double) {
        synchronized(this) {
            val next = meter.learn(chars, seconds)
            if (next === meter) return
            meter = next
            _rate.value = next.rate
            if (++unsaved >= SAVE_EVERY) {
                unsaved = 0
                appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
                    ?.putFloat("chars", next.chars.toFloat())?.putFloat("seconds", next.seconds.toFloat())?.apply()
            }
        }
    }
}
