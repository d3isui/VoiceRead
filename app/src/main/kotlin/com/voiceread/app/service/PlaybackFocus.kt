package com.voiceread.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * English fork: what to do when another app takes the sound, kept apart from Android so that it
 * can be tested. A call or a spoken direction takes it for a while: reading stops and goes on
 * afterwards. Another player takes it for good: reading stops and stays stopped.
 */
class FocusRules {
    /** Reading was stopped by something passing, and goes on when the sound comes back. */
    var resumesWhenBack = false
        private set

    /** The sound was taken. Returns whether reading has to stop now. */
    fun taken(forGood: Boolean, reading: Boolean): Boolean {
        if (reading) {
            resumesWhenBack = !forGood
            return true
        }
        // already stopped: a passing loss changes nothing, a lasting one cancels going on
        if (forGood) resumesWhenBack = false
        return false
    }

    /** The sound is back. Returns whether reading goes on. */
    fun back(): Boolean {
        val goOn = resumesWhenBack
        resumesWhenBack = false
        return goOn
    }

    /** The listener stopped it themselves, or started it: nothing is waiting to go on. */
    fun settledByListener() {
        resumesWhenBack = false
    }
}

/**
 * Asks Android for the sound while a book is read aloud, and stops reading when it is taken away
 * or the headphones come out. The app used to do neither: it read on over phone calls and other
 * players, and out of the phone's speaker when headphones were unplugged.
 */
class PlaybackFocus(
    context: Context,
    private val isReading: () -> Boolean,
    /** Stop reading, keeping the request for the sound. */
    private val stopForNow: () -> Unit,
    private val goOn: () -> Unit,
    /** Stop reading as if the listener had pressed pause. */
    private val stopAsListener: () -> Unit
) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val rules = FocusRules()
    private var held = false
    private var watchingPlugs = false

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                synchronized(this) { held = false }
                if (rules.taken(forGood = true, reading = isReading())) stopForNow()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                if (rules.taken(forGood = false, reading = isReading())) stopForNow()
            AudioManager.AUDIOFOCUS_GAIN -> if (rules.back()) goOn()
        }
    }

    // speech turned down under other sound is no use: it stops instead
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
        .build()

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isReading()) stopAsListener()
        }
    }

    /** Before reading starts. False when Android will not give the sound, as during a call. */
    @Synchronized
    fun acquire(): Boolean {
        rules.settledByListener()
        if (!held) {
            held = runCatching { audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(true)
        }
        if (held && !watchingPlugs) {
            runCatching {
                ContextCompat.registerReceiver(
                    app, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED
                )
                watchingPlugs = true
            }
        }
        return held
    }

    /** When the listener stops reading, or the book ends. */
    @Synchronized
    fun release() {
        rules.settledByListener()
        if (held) {
            runCatching { audio.abandonAudioFocusRequest(request) }
            held = false
        }
        if (watchingPlugs) {
            runCatching { app.unregisterReceiver(unplugged) }
            watchingPlugs = false
        }
    }
}
