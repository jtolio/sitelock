package dev.sitelock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo

/**
 * Runs while locked so installs are noticed right away: Policy.enforce() hides each new
 * app (and any browser) as soon as it lands. PACKAGE_ADDED isn't delivered to manifest
 * receivers, hence a foreground service. We don't hold POST_NOTIFICATIONS, so its
 * notification isn't shown; it only appears in the quick settings "active apps" list.
 */
class InstallWatcher : Service() {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = Policy.enforce(ctx)
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Install watcher", NotificationManager.IMPORTANCE_MIN),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("SiteLock is locked")
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        // CHANGED too: an update or component toggle can turn an existing app into a browser.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED) // system broadcasts still arrive
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Policy.isLocked(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        Policy.enforce(this) // catch anything installed while we weren't running
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        private const val CHANNEL = "watcher"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, InstallWatcher::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, InstallWatcher::class.java))
        }
    }
}
