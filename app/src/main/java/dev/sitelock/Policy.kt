package dev.sitelock

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.UserManager

/** Allowlist storage plus the device-owner lockdown. */
object Policy {
    private const val PREFS = "sitelock"
    private const val KEY_SITES = "sites"
    private const val KEY_HIDDEN = "hidden"
    private const val KEY_LOCKED = "locked"
    private const val KEY_ORG = "org"
    private const val KEY_RELOCK_AT = "relock_at"
    private const val KEY_KNOWN = "known"

    // Always hidden while locked, even if it stops showing up as a browser.
    private const val VANADIUM = "app.vanadium.browser"

    private val RESTRICTIONS = listOf(
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_ADD_MANAGED_PROFILE,
        "no_add_private_profile", // UserManager.DISALLOW_ADD_PRIVATE_PROFILE, API 35
        UserManager.DISALLOW_SAFE_BOOT,
    )

    // Set by older versions. They blocked app updates too (sandboxed Play counts as an
    // unknown source on GrapheneOS); new installs are now hidden by InstallWatcher instead.
    private val RETIRED_RESTRICTIONS = listOf(
        UserManager.DISALLOW_INSTALL_APPS,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun admin(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)

    private fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)

    fun isOwner(ctx: Context) = dpm(ctx).isDeviceOwnerApp(ctx.packageName)

    fun isLocked(ctx: Context) = prefs(ctx).getBoolean(KEY_LOCKED, false)

    fun sites(ctx: Context): List<String> =
        prefs(ctx).getStringSet(KEY_SITES, emptySet())!!.sorted()

    fun setSites(ctx: Context, sites: Collection<String>) {
        prefs(ctx).edit().putStringSet(KEY_SITES, sites.mapNotNull(::normalize).toSet()).apply()
    }

    /**
     * Accepts "Example.com", "https://www.example.com/path", "host:8080", etc. and returns
     * the bare host (plus ":port" if one was given), or "http://host[:port]" when given an
     * explicit http:// URL (for http-only devices like local sensors, so links to them use http).
     */
    fun normalize(site: String): String? {
        val s = site.trim().lowercase()
        if (s.isEmpty()) return null
        val http = s.startsWith("http://")
        val uri = Uri.parse(if ("://" in s) s else "https://$s")
        val host = uri.host?.trimEnd('.')
        if (host.isNullOrEmpty()) return null
        val port = uri.port.takeUnless { it == -1 || it == (if (http) 80 else 443) }
        val hostPort = if (port != null) "$host:$port" else host
        return if (http) "http://$hostPort" else hostPort
    }

    /** The host[:port] part of an allowlist entry. */
    fun hostOf(entry: String) = entry.removePrefix("http://")

    /** Start URL for the entry whose host[:port] is [host]: http:// if it was added that way. */
    fun urlFor(ctx: Context, host: String): String {
        val entry = sites(ctx).firstOrNull { hostOf(it) == host } ?: host
        return if (entry.startsWith("http://")) "$entry/" else "https://$entry/"
    }

    /**
     * A site allows itself and all of its subdomains, over http or https. An entry with
     * a port allows only that port; one without allows any port.
     */
    fun isAllowed(ctx: Context, uri: Uri): Boolean {
        val h = uri.host?.lowercase()?.trimEnd('.') ?: return false
        return sites(ctx).any { entry ->
            val allowed = Uri.parse("http://" + hostOf(entry))
            val host = allowed.host ?: return@any false
            (h == host || h.endsWith(".$host")) && (allowed.port == -1 || allowed.port == portOf(uri))
        }
    }

    private fun portOf(uri: Uri) = if (uri.port != -1) uri.port else if (uri.scheme == "http") 80 else 443

    /**
     * Hide every other browser and block new users/safe mode. Apps installed from now on
     * are hidden until allow()ed; installed apps can still be updated.
     */
    fun lock(ctx: Context) {
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        RESTRICTIONS.forEach { r -> runCatching { dpm.addUserRestriction(admin, r) } }
        RETIRED_RESTRICTIONS.forEach { r -> runCatching { dpm.clearUserRestriction(admin, r) } }

        prefs(ctx).edit().putStringSet(KEY_KNOWN, installedPackages(ctx)).putBoolean(KEY_LOCKED, true).apply()
        enforce(ctx)
        setRelockAt(ctx, null)
        InstallWatcher.start(ctx)
    }

    /**
     * While locked: hide every browser, and every app installed since lock() that hasn't
     * been allow()ed. Runs on lock and whenever InstallWatcher sees a package change.
     */
    fun enforce(ctx: Context) {
        if (!isLocked(ctx)) return
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        val known = prefs(ctx).getStringSet(KEY_KNOWN, null)
            ?: installedPackages(ctx).also { prefs(ctx).edit().putStringSet(KEY_KNOWN, it).apply() }
        val added = installedPackages(ctx) - known - ctx.packageName

        val hidden = (prefs(ctx).getStringSet(KEY_HIDDEN, emptySet())!! + otherBrowsers(ctx) + VANADIUM + added)
            .filter { pkg -> runCatching { dpm.setApplicationHidden(admin, pkg, true) }.getOrDefault(false) || isHidden(ctx, pkg) }
            .toSet()
        prefs(ctx).edit().putStringSet(KEY_HIDDEN, hidden).apply()
    }

    /** Unhide apps installed while locked. Browsers stay hidden. */
    fun allow(ctx: Context, pkgs: Collection<String>) {
        val p = prefs(ctx)
        p.edit()
            .putStringSet(KEY_KNOWN, p.getStringSet(KEY_KNOWN, emptySet())!! + pkgs)
            .putStringSet(KEY_HIDDEN, p.getStringSet(KEY_HIDDEN, emptySet())!! - pkgs.toSet())
            .apply()
        pkgs.forEach { pkg -> runCatching { dpm(ctx).setApplicationHidden(admin(ctx), pkg, false) } }
        enforce(ctx) // re-hides any that turn out to be browsers
    }

    /**
     * Undo lock(): restrictions lifted, hidden browsers restored. Still device owner.
     * With [minutes], lock() runs again automatically after that long; null means never.
     */
    fun unlock(ctx: Context, minutes: Long? = null) {
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        InstallWatcher.stop(ctx)
        (RESTRICTIONS + RETIRED_RESTRICTIONS).forEach { r -> runCatching { dpm.clearUserRestriction(admin, r) } }
        val hidden = prefs(ctx).getStringSet(KEY_HIDDEN, emptySet())!!
        prefs(ctx).edit().remove(KEY_HIDDEN).remove(KEY_KNOWN).putBoolean(KEY_LOCKED, false).apply()
        hidden.forEach { pkg -> runCatching { dpm.setApplicationHidden(admin, pkg, false) } }
        setRelockAt(ctx, minutes?.let { System.currentTimeMillis() + it * 60_000 })
    }

    /** Wall-clock millis when a timed unlock ends, or null if there's none pending. */
    fun relockAt(ctx: Context): Long? =
        prefs(ctx).getLong(KEY_RELOCK_AT, 0).takeIf { it > 0 && !isLocked(ctx) }

    private fun setRelockAt(ctx: Context, at: Long?) {
        val edit = prefs(ctx).edit()
        if (at != null) edit.putLong(KEY_RELOCK_AT, at) else edit.remove(KEY_RELOCK_AT)
        edit.apply()
        scheduleRelock(ctx)
    }

    /**
     * (Re)arms the relock alarm from prefs. Alarms don't survive reboots or app updates,
     * so RelockReceiver calls this again after those.
     */
    fun scheduleRelock(ctx: Context) {
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(
            ctx, 0,
            Intent(ctx, RelockReceiver::class.java).setAction(RelockReceiver.ACTION_RELOCK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = relockAt(ctx)
        if (at == null) alarms.cancel(pending)
        else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) // fires at once if already past
    }

    /** unlock() and give up device owner entirely. */
    fun release(ctx: Context) {
        unlock(ctx, null)
        dpm(ctx).clearDeviceOwnerApp(ctx.packageName)
    }

    /**
     * Name on the lock screen's "This device belongs to <name>". Android always shows
     * that line on a device with a device owner; blank reverts to "your organization".
     */
    fun setOrganization(ctx: Context, name: String) {
        val org = name.trim().ifEmpty { null }
        dpm(ctx).setOrganizationName(admin(ctx), org)
        prefs(ctx).edit().putString(KEY_ORG, org).apply()
    }

    // Kept in prefs: getOrganizationName() throws "Calling user is not authorized"
    // for the device owner on current GrapheneOS.
    fun organization(ctx: Context): String? = prefs(ctx).getString(KEY_ORG, null)

    fun hiddenPackages(ctx: Context): List<String> =
        prefs(ctx).getStringSet(KEY_HIDDEN, emptySet())!!.sorted()

    private fun isHidden(ctx: Context, pkg: String) =
        runCatching { dpm(ctx).isApplicationHidden(admin(ctx), pkg) }.getOrDefault(false)

    /** Visible (not hidden) installed packages, system apps included. */
    private fun installedPackages(ctx: Context): Set<String> =
        ctx.packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            .map { it.packageName }
            .toSet()

    /** Packages that open arbitrary web links, i.e. browsers (excluding us). */
    private fun otherBrowsers(ctx: Context): Set<String> {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return ctx.packageManager
            .queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
            .map { it.activityInfo.packageName }
            .filter { it != ctx.packageName }
            .toSet()
    }
}
