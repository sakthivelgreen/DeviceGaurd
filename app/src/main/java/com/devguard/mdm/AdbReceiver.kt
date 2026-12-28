// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * PC-only controls (3.0). The social media block can't be changed in the app, and the Private DNS filter can
 * only be switched between the family ones there; only these ADB broadcasts do the rest. Daily app limits (3.1) are set in the app, but only these broadcasts remove
 * or raise them or give a limited app extra time. Protected by android.permission.DUMP (manifest), which only
 * the ADB shell and the system hold, so other apps can't send them. Examples (full list: README §0 J):
 *
 *   adb shell am broadcast -a com.devguard.mdm.STATUS -n com.devguard.mdm/.AdbReceiver
 *   adb shell am broadcast -a com.devguard.mdm.SOCIAL_ALLOW -n com.devguard.mdm/.AdbReceiver --es pkg com.instagram.android
 *   adb shell am broadcast -a com.devguard.mdm.LIMIT_REMOVE -n com.devguard.mdm/.AdbReceiver --es pkg com.google.android.youtube
 *   adb shell am broadcast -a com.devguard.mdm.DNS_SET -n com.devguard.mdm/.AdbReceiver --es host family.adguard-dns.com
 *
 * The answer is printed by adb as `data="…"`. Work runs on a background thread (network checks, many packages).
 */
class AdbReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.removePrefix("$PREFIX.") ?: return
        if (action !in ACTIONS) return
        val c = context.applicationContext
        val pending = goAsync()
        Thread {
            val msg = try {
                handle(c, action, intent)
            } catch (e: Exception) {
                "Error: ${e.message ?: e.javaClass.simpleName}"
            }
            runCatching { pending.resultData = msg }
            pending.finish()
        }.start()
    }

    private fun run(c: Context, action: String, i: Intent): String {
        if (action == STATUS) return status(c)
        val m = Mdm(c)
        if (!m.isOwner) return "DeviceGuard is not Device Owner, so nothing was changed."
        return when (action) {
            SOCIAL_BLOCK_ON -> SocialBlock.setEnabled(c, true)
            SOCIAL_BLOCK_OFF -> SocialBlock.setEnabled(c, false)
            SOCIAL_ALLOW -> pkg(i)?.let { SocialBlock.allow(c, it) } ?: PKG_HELP
            SOCIAL_BLOCK -> pkg(i)?.let { SocialBlock.block(c, it) } ?: PKG_HELP
            APP_BLOCK -> pkg(i)?.let { p ->
                AppBlock.block(c, p)?.let { "Error: $it" }
                    ?: "${Apps.label(c, p)} ($p) is blocked. ${if (SocialBlock.isInstalled(c, p)) "It's paused now (its data is kept)." else "It isn't on the phone: it will be removed if it's installed."}"
            } ?: PKG_HELP
            APP_UNBLOCK -> pkg(i)?.let { AppBlock.unblock(c, it) } ?: PKG_HELP
            TOR_BLOCK_ON -> AppBlock.setTor(c, true)
            TOR_BLOCK_OFF -> AppBlock.setTor(c, false)
            LIMIT_SET -> pkg(i)?.let { p -> minutes(i)?.let { limitSet(c, p, it) } ?: MIN_HELP } ?: PKG_HELP
            LIMIT_REMOVE -> pkg(i)?.let { limitRemove(c, it) } ?: PKG_HELP
            LIMIT_EXTRA -> pkg(i)?.let { p -> minutes(i)?.let { limitExtra(c, p, it) } ?: MIN_HELP } ?: PKG_HELP
            SITE_LOCK_ON -> {
                SiteLock.set(c, true)
                "Site timers LOCKED: Digital Wellbeing can't be opened, its data and Chrome's can't be cleared, Chrome incognito is off." + watchNote(c)
            }
            SITE_LOCK_OFF -> { SiteLock.set(c, false); "Site timers unlocked: Digital Wellbeing can be opened to change them." }
            DNS_SET -> {
                val host = i.getStringExtra("host")?.let { PrivateDns.normalizeHost(it) }
                if (host == null) "Give the DNS-over-TLS host, e.g. --es host family.adguard-dns.com"
                else { val r = PrivateDns.apply(c, host); GuardService.refresh(c); r }
            }
            DNS_OFF -> PrivateDns.apply(c, null)
            DNS_FALLBACK_ON -> { SmartDns.setAuto(c, true); "Automatic fallback ON: on a Wi-Fi that blocks the filter's DNS (port 853), Private DNS switches to Automatic there." }
            DNS_FALLBACK_OFF -> { SmartDns.setAuto(c, false); "Automatic fallback OFF: the filter is enforced on every network (a Wi-Fi that blocks port 853 then has no internet)." }
            LINK_PAIR -> PcLink.pair(c, i.getStringExtra("hash"), i.getStringExtra("pc"))
            LINK_OFF -> PcLink.off(c)
            RELEASE -> {
                m.releaseAll()
                PcLink.off(c)
                "Device Owner removed: every policy was released. DeviceGuard can now be uninstalled."
            }
            else -> "Unknown command"
        }
    }

    private fun pkg(i: Intent): String? = i.getStringExtra("pkg")?.let { SocialBlock.parse(it) }

    /** --ei minutes N, 1–1440; null if missing or out of range. */
    private fun minutes(i: Intent): Int? =
        if (i.hasExtra("minutes")) i.getIntExtra("minutes", 0).takeIf { it in 1..ScreenTime.MAX_MIN } else null

    private fun limitSet(c: Context, pkg: String, min: Int): String {
        AppControl.protectedReason(c, pkg)?.let { return "Error: $it" }
        val before = ScreenTime.limits(c)[pkg]
        ScreenTime.setLimit(c, pkg, min, fromPc = true)
        ScreenTime.evaluate(c)
        return "Daily limit for ${Apps.label(c, pkg)}: $min min a day" + (before?.let { " (was $it min)" } ?: " (new)") + "." + accessNote(c)
    }

    private fun limitRemove(c: Context, pkg: String): String {
        if (!ScreenTime.hasLimit(c, pkg)) return "${Apps.label(c, pkg)} has no daily limit."
        ScreenTime.setLimit(c, pkg, null, fromPc = true)
        ScreenTime.clearTempAllow(c, pkg)
        ScreenTime.evaluate(c)
        return "Daily limit for ${Apps.label(c, pkg)} removed."
    }

    private fun limitExtra(c: Context, pkg: String, min: Int): String {
        val today = ScreenTime.addExtra(c, pkg, min)
            ?: return "${Apps.label(c, pkg)} may run for $min more minutes, even in a schedule (it has no daily limit)."
        return "${Apps.label(c, pkg)} has $min more minutes today: ${ScreenTime.fmt(today * 60_000L)} in total. The daily limit is back tomorrow." + accessNote(c)
    }

    private fun accessNote(c: Context) =
        if (ScreenTime.hasUsageAccess(c)) "" else " Usage access is OFF, so apps with a limit stay paused until you run:\n${ScreenTime.ADB_USAGE}"

    private fun watchNote(c: Context) =
        if (ScreenTime.hasUsageAccess(c)) "" else " WARNING: usage access is OFF, so Digital Wellbeing can still be opened. Run:\n${ScreenTime.ADB_USAGE}"

    private fun status(c: Context): String {
        val m = Mdm(c)
        val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0) }.getOrNull()
        val sb = StringBuilder()
        sb.append("DeviceGuard ${v?.versionName} (${v?.longVersionCode}) · Device Owner: ${if (m.isOwner) "yes" else "NO"}\n")

        val allowed = SocialBlock.allowedNow(c).map { SocialBlock.label(c, it) }
        sb.append("Social media block: ${onOff(SocialBlock.enabled(c))} · allowed: ${if (allowed.isEmpty()) "none" else allowed.joinToString()}\n")
        val extra = SocialBlock.extra(c)
        if (extra.isNotEmpty()) sb.append("  also blocked from the PC: ${extra.joinToString { SocialBlock.label(c, it) }}\n")
        val onPhone = SocialBlock.blockedInstalled(c)
        sb.append("  blocked apps on the phone (paused): ${if (onPhone.isEmpty()) "none" else onPhone.joinToString { SocialBlock.label(c, it) }}\n")

        sb.append(AppBlock.status(c))

        // One line per limit: "  <package> (<name>): N min/day · used today: … [· limit today: N min] [· paused] [· extra time until HH:MM]"
        val limits = ScreenTime.limits(c)
        sb.append("Daily limits: ${limits.size}")
        sb.append(" · usage access: ${if (ScreenTime.hasUsageAccess(c)) "yes" else "NO (run: ${ScreenTime.ADB_USAGE})"}\n")
        if (limits.isNotEmpty()) {
            val usage = runCatching { ScreenTime.usageToday(c) }.getOrDefault(emptyMap())
            val paused = Prefs.stSuspended(c)
            limits.toSortedMap().forEach { (p, min) ->
                sb.append("  $p (${Apps.label(c, p)}): $min min/day · used today: ${ScreenTime.fmt(usage[p] ?: 0L)}")
                val todayMin = ScreenTime.limitToday(c, p, min)
                if (todayMin > min) sb.append(" · limit today: $todayMin min")
                if (p in paused) sb.append(" · paused")
                ScreenTime.allowedUntil(c, p).takeIf { it > 0 }?.let { sb.append(" · extra time until ${ScreenTime.clock(it)}") }
                sb.append("\n")
            }
        }

        sb.append("Site timer lock: ${onOff(SiteLock.on(c))}${if (SiteLock.on(c)) watchNote(c) else ""}\n")

        sb.append("PC link: ${if (PcLink.on(c)) "ON · paired PCs: ${PcLink.pcs(c).joinToString()}" else "OFF"}\n")

        val want = Prefs.privateDnsHost(c)
        val now = PrivateDns.currentHost(c)
        sb.append("Private DNS: ${want?.let { "$it (locked)" } ?: "OFF"} · Android now: ${now ?: "Automatic/off"}")
        sb.append(" · fallback: ${onOff(SmartDns.autoOn(c))}${if (SmartDns.fallbackActive(c)) " (ACTIVE on this Wi-Fi)" else ""}")
        sb.append(" · WRITE_SECURE_SETTINGS: ${if (PrivateDns.canWrite(c)) "yes" else "no (run: ${PrivateDns.ADB_GRANT})"}")
        return sb.toString()
    }

    private fun onOff(b: Boolean) = if (b) "ON" else "OFF"

    companion object {
        /** Runs one PC command; also used by [PcLink]. Blocking. */
        fun handle(c: Context, action: String, i: Intent): String = AdbReceiver().run(c, action, i)

        const val PREFIX = "com.devguard.mdm"
        const val STATUS = "STATUS"
        const val SOCIAL_BLOCK_ON = "SOCIAL_BLOCK_ON"
        const val SOCIAL_BLOCK_OFF = "SOCIAL_BLOCK_OFF"
        const val SOCIAL_ALLOW = "SOCIAL_ALLOW"
        const val SOCIAL_BLOCK = "SOCIAL_BLOCK"
        const val APP_BLOCK = "APP_BLOCK"
        const val APP_UNBLOCK = "APP_UNBLOCK"
        const val TOR_BLOCK_ON = "TOR_BLOCK_ON"
        const val TOR_BLOCK_OFF = "TOR_BLOCK_OFF"
        const val LIMIT_SET = "LIMIT_SET"
        const val LIMIT_REMOVE = "LIMIT_REMOVE"
        const val LIMIT_EXTRA = "LIMIT_EXTRA"
        const val SITE_LOCK_ON = "SITE_LOCK_ON"
        const val SITE_LOCK_OFF = "SITE_LOCK_OFF"
        const val DNS_SET = "DNS_SET"
        const val DNS_OFF = "DNS_OFF"
        const val DNS_FALLBACK_ON = "DNS_FALLBACK_ON"
        const val DNS_FALLBACK_OFF = "DNS_FALLBACK_OFF"
        const val LINK_PAIR = "LINK_PAIR"
        const val LINK_OFF = "LINK_OFF"
        const val RELEASE = "RELEASE"

        val ACTIONS = setOf(
            STATUS, SOCIAL_BLOCK_ON, SOCIAL_BLOCK_OFF, SOCIAL_ALLOW, SOCIAL_BLOCK,
            APP_BLOCK, APP_UNBLOCK, TOR_BLOCK_ON, TOR_BLOCK_OFF, LIMIT_SET, LIMIT_REMOVE, LIMIT_EXTRA,
            SITE_LOCK_ON, SITE_LOCK_OFF, DNS_SET, DNS_OFF, DNS_FALLBACK_ON, DNS_FALLBACK_OFF, LINK_PAIR, LINK_OFF, RELEASE,
        )

        private const val PKG_HELP = "Give the app's package name, e.g. --es pkg com.instagram.android"
        private const val MIN_HELP = "minutes must be 1–1440 (use --ei minutes 30)"

        /** The ADB command for [action], shown in the app so it can be copied. */
        fun command(action: String, extras: String = ""): String =
            "adb shell am broadcast -a $PREFIX.$action -n ${BuildConfig.APPLICATION_ID}/.AdbReceiver" +
                (if (extras.isBlank()) "" else " $extras")
    }
}
