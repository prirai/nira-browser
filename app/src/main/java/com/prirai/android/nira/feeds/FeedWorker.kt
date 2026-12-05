package com.prirai.android.nira.feeds

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.R
import java.util.concurrent.TimeUnit

/** Periodically checks subscribed feeds and notifies about new items. */
internal class FeedWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val force = inputData.getBoolean(KEY_FORCE, false)
        val store = FeedStore.getInstance(applicationContext)
        val now = System.currentTimeMillis()
        val updated = store.all().map { sub ->
            val feed = store.fetchFeed(sub.url) ?: return@map sub
            val seen = sub.seenIds.toHashSet()
            var fresh = feed.items.filter { it.id !in seen }
            // Debug "Check now" replays the newest posts so notifications can be tested on demand.
            if (force && fresh.isEmpty()) fresh = feed.items.take(2)
            if (fresh.isNotEmpty() && sub.notify) notify(sub, fresh)
            sub.copy(seenIds = (sub.seenIds + fresh.map { it.id }).distinct(), lastChecked = now)
        }
        // Re-read so subscriptions added or removed while we ran are not clobbered.
        val current = store.all().associateBy { it.url }
        store.save(updated.mapNotNull { u -> current[u.url]?.let { u.copy(notify = it.notify) } } +
            current.values.filter { c -> updated.none { it.url == c.url } })
        return Result.success()
    }

    private fun notify(sub: FeedSubscription, items: List<FeedItem>) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val manager = NotificationManagerCompat.from(context)
        val shown = items.take(MAX_PER_FEED)
        shown.forEachIndexed { i, item ->
            val intent = Intent(Intent.ACTION_VIEW, item.link.toUri(), context, BrowserActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(
                context, (sub.url + item.id).hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(sub.title)
                .setContentText(item.title)
                .setStyle(NotificationCompat.BigTextStyle().bigText(item.title))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setGroup(sub.url)
                .build()
            runCatching { manager.notify((sub.url + item.id).hashCode() + i, n) }
        }
        if (items.size > shown.size) {
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(sub.title)
                .setContentText(context.getString(R.string.feeds_more_items, items.size - shown.size))
                .setGroup(sub.url)
                .setAutoCancel(true)
                .build()
            runCatching { manager.notify(sub.url.hashCode(), n) }
        }
    }

    companion object {
        private const val WORK_NAME = "nira.feeds.check"
        private const val CHANNEL = "nira_feeds"
        private const val MAX_PER_FEED = 5
        private const val KEY_FORCE = "force"

        /** Runs a check immediately. In debug builds it also re-notifies the latest posts. */
        fun checkNow(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<FeedWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(androidx.work.workDataOf(KEY_FORCE to com.prirai.android.nira.BuildConfig.DEBUG))
                .build()
            WorkManager.getInstance(context.applicationContext).enqueue(request)
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.feeds), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

        /** Schedules the check while there are subscriptions and cancels it otherwise. */
        fun sync(context: Context) {
            val app = context.applicationContext
            val wm = WorkManager.getInstance(app)
            if (FeedStore.getInstance(app).all().isEmpty()) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<FeedWorker>(60, TimeUnit.MINUTES, 15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
