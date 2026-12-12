package com.qscapital.qtube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat

/** Keeps audio alive with the screen off / app in background. */
class PlaybackService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "toggle" -> Player.toggle()
            "stop" -> {
                Player.pause()
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                return START_NOT_STICKY
            }
        }
        val n = build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
        Player.onChange = { getSystemService(NotificationManager::class.java).notify(1, build()) }
        return START_NOT_STICKY
    }

    override fun onDestroy() { Player.onChange = null; super.onDestroy() }

    private fun pi(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun build(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("play", "Background play", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "play")
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(Player.title)
            .setContentText(if (Player.playing) "Playing" else "Paused")
            .setContentIntent(open)
            .setOngoing(Player.playing)
            .setSilent(true)
            .addAction(0, if (Player.playing) "Pause" else "Play", pi("toggle", 1))
            .addAction(0, "Close", pi("stop", 2))
            .build()
    }
}
