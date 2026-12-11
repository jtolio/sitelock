package dev.sitelock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Ends a timed unlock: relocks when the alarm fires, re-arms it after reboots and updates.
 * Also restarts InstallWatcher after those if locked.
 */
class RelockReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Policy.isLocked(ctx)) InstallWatcher.start(ctx)
        val at = Policy.relockAt(ctx) ?: return
        if (intent.action == ACTION_RELOCK || System.currentTimeMillis() >= at) {
            if (Policy.isOwner(ctx)) Policy.lock(ctx)
        } else {
            Policy.scheduleRelock(ctx)
        }
    }

    companion object {
        const val ACTION_RELOCK = "dev.sitelock.RELOCK_ALARM"
    }
}
