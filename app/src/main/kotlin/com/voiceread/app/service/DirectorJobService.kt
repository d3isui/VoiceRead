package com.voiceread.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.voiceread.app.MainActivity
import com.voiceread.app.R
import com.voiceread.app.VoiceReadApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * English fork: the notification shown while the PC director works on a book.
 *
 * The work itself is done by [DirectorRunner]. This service exists because Android closes the
 * network connections of an app that is in the background with nothing to show for it ("Software
 * caused connection abort"), and a question to the director can wait minutes for its answer. An app
 * with a visible, ongoing notification keeps its connections with the screen off. It ends with the job.
 */
class DirectorJobService : Service() {
    companion object {
        private const val ACTION_STOP = "com.voiceread.app.DIRECTOR_STOP"
        private const val CHANNEL_ID = "voiceread_director"
        private const val NOTIF_ID = 2031
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private val runner: DirectorRunner get() = (application as VoiceReadApp).directorRunner

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) runner.stop()
        // always, and at once: a service started this way must show its notification within seconds
        show(runner.state.value)
        if (watching == null) {
            watching = scope.launch {
                runner.state.collect { state ->
                    if (state.running) {
                        show(state)
                    } else {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(state: DirectorJobState) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "VoiceRead PC director", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 20, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 21, Intent(this, DirectorJobService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val line = state.progressLine().ifEmpty { "Finishing" }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (state.pcName.isEmpty()) "The PC director is working" else "The director on ${state.pcName} is working")
            .setContentText(line)
            .setSmallIcon(R.drawable.ic_tile_mic)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        when {
            state.phase == DirectorJobState.PHASE_READ && state.total > 0 -> builder.setProgress(state.total, (state.chapter - 1).coerceAtLeast(0), false)
            state.steps > 0 -> builder.setProgress(state.steps, (state.step - 1).coerceAtLeast(0), false)
            else -> builder.setProgress(0, 0, true)
        }
        val notification: Notification = builder.build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }
    }
}
