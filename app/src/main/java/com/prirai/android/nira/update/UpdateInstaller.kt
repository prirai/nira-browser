package com.prirai.android.nira.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import android.widget.Toast
import java.io.File

/**
 * Hands the downloaded APK off to the system package installer.
 *
 * The actual bytes-to-install flow is Android's responsibility - we
 * only stream the APK into a session. The system installer then:
 *   1. Verifies the APK signature against the currently-installed
 *      Nira signature. A mismatch (e.g. the user flashed a release
 *      build after sideloading a debug build) is rejected with a
 *      visible error - that is the correct failure mode.
 *   2. Shows the "Install an update to this app" prompt, including
 *      the version diff and permissions delta.
 *   3. Rolls the APK into the installed app on tap.
 *
 * A [PackageInstaller] session is used rather than ACTION_VIEW on a
 * FileProvider URI: some installers fail to read the cache URI and
 * report "Could not fetch package info". The user still confirms
 * the install via the system prompt.
 *
 * Requires `android.permission.REQUEST_INSTALL_PACKAGES` and the
 * [UpdateInstallReceiver] manifest entry.
 */
internal object UpdateInstaller {

    private const val TAG = "NiraUpdateInstall"

    /**
     * Stage [apk] in a PackageInstaller session and commit it. Returns
     * `true` if the session was committed (the install prompt follows),
     * `false` if the file is missing or the session could not be created.
     */
    fun installApk(context: Context, apk: File): Boolean {
        if (!apk.exists() || apk.length() <= 0) {
            Log.w(TAG, "install aborted: apk missing or empty at ${apk.path}")
            return false
        }

        val appContext = context.applicationContext
        val installer = appContext.packageManager.packageInstaller
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                .apply { setSize(apk.length()) }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("nira-update.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val callback = PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    Intent(appContext, UpdateInstallReceiver::class.java).setPackage(appContext.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(callback.intentSender)
            }
            Log.i(TAG, "install session $sessionId committed for ${apk.name}")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "PackageInstaller session failed", t)
            false
        }
    }
}

/** Receives PackageInstaller status; launches the system confirmation prompt when needed. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    confirm?.let { context.startActivity(it) }
                } catch (t: Throwable) {
                    Log.w("NiraUpdateInstall", "could not launch install confirmation", t)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i("NiraUpdateInstall", "install succeeded")
            else -> {
                Log.w("NiraUpdateInstall", "install failed: status=$status $message")
                Toast.makeText(context, "Update failed: ${message ?: "status $status"}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
