package com.prirai.android.nira.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.R
import com.prirai.android.nira.preferences.UserPreferences

/**
 * Optional foreground service that keeps the process, and so the autopush socket in [NiraWebPush],
 * alive while the browser is closed. Controlled by a setting; the notification has a Stop action.
 */
class PushService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            UserPreferences(this).pushServiceEnabled = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, PushService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.push_service))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.torrent_shutdown), stop)
            .build()
        ServiceCompat.startForeground(
            this, ID, notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        return START_STICKY
    }

    companion object {
        private const val CHANNEL = "nira_push_service"
        private const val ID = 7301
        private const val ACTION_STOP = "com.prirai.android.nira.push.STOP"

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.push_service), NotificationManager.IMPORTANCE_MIN),
            )
        }

        /** Starts or stops the service to match the setting. */
        fun sync(context: Context) {
            val app = context.applicationContext
            if (UserPreferences(app).pushServiceEnabled) {
                runCatching { ContextCompat.startForegroundService(app, Intent(app, PushService::class.java)) }
            } else {
                app.stopService(Intent(app, PushService::class.java))
            }
        }
    }
}
