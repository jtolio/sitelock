package dev.sitelock

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * adb control channel (see sitelock.sh). Only senders holding DUMP, i.e. adb shell,
 * can reach this. The reply shows up in `am broadcast` output as data="...".
 *
 *   am broadcast -n dev.sitelock/.CommandReceiver -a dev.sitelock.<CMD> [--es arg <value>]
 */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val cmd = intent.action?.removePrefix("dev.sitelock.") ?: return
        val arg = intent.getStringExtra("arg").orEmpty()

        val reply = runCatching {
            if (cmd in setOf("LOCK", "UNLOCK", "RELEASE", "ORG", "ALLOW") && !Policy.isOwner(ctx)) {
                error("not device owner; run: adb shell dpm set-device-owner dev.sitelock/.AdminReceiver")
            }
            when (cmd) {
                "SET" -> Policy.setSites(ctx, arg.split(',', ' ', '\n'))
                "ADD" -> {
                    // Re-adding a host (e.g. switching it to http://) replaces the old entry.
                    val added = arg.split(',', ' ').mapNotNull(Policy::normalize)
                    val hosts = added.map(Policy::hostOf).toSet()
                    Policy.setSites(ctx, Policy.sites(ctx).filter { Policy.hostOf(it) !in hosts } + added)
                }
                "REMOVE" -> {
                    val gone = arg.split(',', ' ').mapNotNull(Policy::normalize).map(Policy::hostOf).toSet()
                    Policy.setSites(ctx, Policy.sites(ctx).filter { Policy.hostOf(it) !in gone })
                }
                "LOCK" -> Policy.lock(ctx)
                // arg: minutes until it relocks by itself, or "never". sitelock.sh defaults to 4h.
                "UNLOCK" -> Policy.unlock(ctx, when (arg) {
                    "never" -> null
                    "" -> 240L
                    else -> arg.toLongOrNull()?.takeIf { it > 0 } ?: error("bad expiry: $arg")
                })
                "ALLOW" -> Policy.allow(ctx, arg.split(',', ' ').filter { it.isNotEmpty() })
                "RELEASE" -> Policy.release(ctx)
                "ORG" -> Policy.setOrganization(ctx, arg)
                "STATUS" -> Unit
                else -> error("unknown command $cmd")
            }
            status(ctx)
        }.getOrElse { "ERROR: ${it.message}" }

        resultCode = if (reply.startsWith("ERROR")) Activity.RESULT_CANCELED else Activity.RESULT_OK
        resultData = reply
    }

    private fun status(ctx: Context) = buildString {
        append("owner=${Policy.isOwner(ctx)} locked=${Policy.isLocked(ctx)}")
        if (!Policy.isLocked(ctx)) {
            val until = Policy.relockAt(ctx)?.let {
                DateTimeFormatter.ofPattern("yyyy-MM-dd_HH:mm").format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
            }
            append(" relocks=${until ?: "never"}")
        }
        append(" org=${Policy.organization(ctx).orEmpty().replace(' ', '_')}")
        append(" sites=${Policy.sites(ctx).joinToString(",")}")
        append(" hidden=${Policy.hiddenPackages(ctx).joinToString(",")}")
    }
}
