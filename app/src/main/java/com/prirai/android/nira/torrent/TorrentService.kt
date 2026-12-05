package com.prirai.android.nira.torrent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Human-readable transfer numbers shared by the notifications and the torrent UI. */
object TorrentFormat {
    fun size(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

    fun rate(context: Context, bytesPerSecond: Int): String = Formatter.formatShortFileSize(context, bytesPerSecond.toLong()) + "/s"

    fun eta(seconds: Long): String = when {
        seconds >= 86_400 -> "${seconds / 86_400}d ${(seconds % 86_400) / 3_600}h"
        seconds >= 3_600 -> "${seconds / 3_600}h ${(seconds % 3_600) / 60}m"
        seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds}s"
    }

    /** `42% · 1.2 MB/s · 3m 10s left` for the row subtitle and the notification. */
    fun summary(context: Context, item: TorrentItem): String = buildList {
        add("${(item.progress * 100).toInt()}%")
        when (item.phase) {
            TorrentPhase.DOWNLOADING -> {
                add(rate(context, item.downRate))
                item.etaSeconds?.let { add("${eta(it)} left") }
            }
            TorrentPhase.SEEDING -> add("↑ ${rate(context, item.upRate)}")
            TorrentPhase.METADATA -> add(context.getString(R.string.torrent_fetching_metadata))
            TorrentPhase.CHECKING -> add(context.getString(R.string.torrent_checking))
            TorrentPhase.SAVING -> add(context.getString(R.string.torrent_saving))
            TorrentPhase.PAUSED -> add(context.getString(R.string.paused))
            TorrentPhase.COMPLETE -> add(context.getString(R.string.completed))
            TorrentPhase.ERROR -> add(item.error ?: context.getString(R.string.failed))
        }
        if (item.phase == TorrentPhase.DOWNLOADING || item.phase == TorrentPhase.SEEDING) {
            add(context.getString(R.string.torrent_peers_seeds, item.peers, item.seeds))
        }
    }.joinToString(" · ")
}

object TorrentNotifications {
    const val PROGRESS_CHANNEL = "nira_torrent_progress"
    const val PROMPT_CHANNEL = "nira_torrent_prompt"
    const val PROGRESS_ID = 7201
    const val ACTION_SEED = "com.prirai.android.nira.torrent.SEED"
    const val ACTION_NO_SEED = "com.prirai.android.nira.torrent.NO_SEED"
    const val ACTION_PAUSE = "com.prirai.android.nira.torrent.PAUSE"
    const val ACTION_RESUME = "com.prirai.android.nira.torrent.RESUME"
    const val ACTION_SHUTDOWN = "com.prirai.android.nira.torrent.SHUTDOWN"
    const val EXTRA_HASH = "hash"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, context.getString(R.string.torrent_channel_progress), NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(PROMPT_CHANNEL, context.getString(R.string.torrent_channel_prompt), NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun promptId(hash: String) = 7300 + (hash.hashCode() and 0xFFFF)

    private fun action(context: Context, action: String, hash: String): PendingIntent {
        val intent = Intent(context, TorrentActionReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_HASH, hash)
        return PendingIntent.getBroadcast(
            context,
            (action + hash).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun postSeedPrompt(context: Context, hash: String, name: String) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, PROMPT_CHANNEL)
            .setSmallIcon(R.drawable.ic_baseline_download_24)
            .setContentTitle(context.getString(R.string.torrent_complete_title, name))
            .setContentText(context.getString(R.string.torrent_seed_question))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.torrent_seed_question)))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .addAction(0, context.getString(R.string.torrent_seed), action(context, ACTION_SEED, hash))
            .addAction(0, context.getString(R.string.torrent_dont_seed), action(context, ACTION_NO_SEED, hash))
            .build()
        notify(context, promptId(hash), notification)
    }

    fun cancelPrompt(context: Context, hash: String) {
        NotificationManagerCompat.from(context).cancel(promptId(hash))
    }

    fun buildProgress(context: Context, active: List<TorrentItem>): android.app.Notification {
        ensureChannels(context)
        val builder = NotificationCompat.Builder(context, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_baseline_download_24)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
        val single = active.singleOrNull()
        if (single != null) {
            builder.setContentTitle(single.name)
                .setContentText(TorrentFormat.summary(context, single))
                .setProgress(100, (single.progress * 100).toInt(), single.phase == TorrentPhase.METADATA || single.phase == TorrentPhase.CHECKING)
            if (single.phase == TorrentPhase.PAUSED) {
                builder.addAction(0, context.getString(R.string.resume), action(context, ACTION_RESUME, single.hash))
            } else {
                builder.addAction(0, context.getString(R.string.pause), action(context, ACTION_PAUSE, single.hash))
            }
        } else {
            val down = active.sumOf { it.downRate }
            val up = active.sumOf { it.upRate }
            val wanted = active.sumOf { it.totalWanted }
            val done = active.sumOf { it.totalDone }
            builder.setContentTitle(context.getString(R.string.torrent_active_count, active.size))
                .setContentText("↓ ${TorrentFormat.rate(context, down)}  ↑ ${TorrentFormat.rate(context, up)}")
                .setProgress(100, if (wanted > 0) (done * 100 / wanted).toInt() else 0, wanted == 0L)
        }
        builder.addAction(0, context.getString(R.string.torrent_shutdown), action(context, ACTION_SHUTDOWN, ""))
        return builder.build()
    }

    fun notify(context: Context, id: Int, notification: android.app.Notification) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
        }
    }
}

/** Handles the Seed / Don't seed / Pause / Resume buttons on torrent notifications. */
class TorrentActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val hash = intent.getStringExtra(TorrentNotifications.EXTRA_HASH) ?: return
        val engine = TorrentEngine.getInstance(context)
        if (intent.action == TorrentNotifications.ACTION_SHUTDOWN) {
            engine.pauseAll()
            return
        }
        when (intent.action) {
            TorrentNotifications.ACTION_SEED -> engine.startSeeding(hash)
            TorrentNotifications.ACTION_NO_SEED -> engine.stopSeeding(hash)
            TorrentNotifications.ACTION_PAUSE -> engine.pause(hash)
            TorrentNotifications.ACTION_RESUME -> engine.resume(hash)
        }
    }
}

/** Foreground service that keeps the process alive and shows live torrent progress. */
class TorrentService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TorrentNotifications.ensureChannels(this)
        ServiceCompat.startForeground(
            this,
            TorrentNotifications.PROGRESS_ID,
            TorrentNotifications.buildProgress(this, emptyList()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (job == null) {
            val engine = TorrentEngine.getInstance(this)
            job = scope.launch {
                engine.items.collect { items ->
                    val active = items.filter { it.isActive }
                    if (active.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        TorrentNotifications.notify(
                            this@TorrentService,
                            TorrentNotifications.PROGRESS_ID,
                            TorrentNotifications.buildProgress(this@TorrentService, active),
                        )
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

    companion object {
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TorrentService::class.java))
        }
    }
}
