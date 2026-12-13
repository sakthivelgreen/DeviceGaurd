// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * PC-only controls (3.0). The social media block, the Snapchat limit and the Private DNS filter can't be changed
 * in the app; only these ADB broadcasts change them. Protected by android.permission.DUMP (manifest), which only
 * the ADB shell and the system hold, so other apps can't send them. Examples (full list: README §0 J):
 *
 *   adb shell am broadcast -a com.devguard.mdm.STATUS -n com.devguard.mdm/.AdbReceiver
 *   adb shell am broadcast -a com.devguard.mdm.SOCIAL_ALLOW -n com.devguard.mdm/.AdbReceiver --es pkg com.instagram.android
 *   adb shell am broadcast -a com.devguard.mdm.SNAPCHAT_LIMIT_ON -n com.devguard.mdm/.AdbReceiver --ei minutes 10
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

    private fun handle(c: Context, action: String, i: Intent): String {
        if (action == STATUS) return status(c)
        val m = Mdm(c)
        if (!m.isOwner) return "DeviceGuard is not Device Owner, so nothing was changed."
        return when (action) {
            SOCIAL_BLOCK_ON -> SocialBlock.setEnabled(c, true)
            SOCIAL_BLOCK_OFF -> SocialBlock.setEnabled(c, false)
            SOCIAL_ALLOW -> pkg(i)?.let { SocialBlock.allow(c, it) } ?: PKG_HELP
            SOCIAL_BLOCK -> pkg(i)?.let { SocialBlock.block(c, it) } ?: PKG_HELP
            SNAPCHAT_LIMIT_ON -> {
                val min = if (i.hasExtra("minutes")) i.getIntExtra("minutes", ScreenTime.SNAP_DEFAULT_MIN) else null
                if (min != null && min !in 1..1440) "minutes must be 1–1440 (use --ei minutes 10)"
                else ScreenTime.setSnapLock(c, true, min)
            }
            SNAPCHAT_LIMIT_OFF -> ScreenTime.setSnapLock(c, false)
            DNS_SET -> {
                val host = i.getStringExtra("host")?.let { PrivateDns.normalizeHost(it) }
                if (host == null) "Give the DNS-over-TLS host, e.g. --es host family.adguard-dns.com"
                else { val r = PrivateDns.apply(c, host); GuardService.refresh(c); r }
            }
            DNS_OFF -> PrivateDns.apply(c, null)
            DNS_FALLBACK_ON -> { SmartDns.setAuto(c, true); "Automatic fallback ON: on a Wi-Fi that blocks the filter's DNS (port 853), Private DNS switches to Automatic there." }
            DNS_FALLBACK_OFF -> { SmartDns.setAuto(c, false); "Automatic fallback OFF: the filter is enforced on every network (a Wi-Fi that blocks port 853 then has no internet)." }
            RELEASE -> {
                m.releaseAll()
                "Device Owner removed: every policy was released. DeviceGuard can now be uninstalled."
            }
            else -> "Unknown command"
        }
    }

    private fun pkg(i: Intent): String? = i.getStringExtra("pkg")?.let { SocialBlock.parse(it) }

    private fun status(c: Context): String {
        val m = Mdm(c)
        val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0) }.getOrNull()
        val sb = StringBuilder()
        sb.append("DeviceGuard ${v?.versionName} (${v?.longVersionCode}) · Device Owner: ${if (m.isOwner) "yes" else "NO"}\n")

        val allowed = SocialBlock.EXCEPTIONS.values + SocialBlock.allowed(c).map { SocialBlock.label(c, it) }
        sb.append("Social media block: ${onOff(SocialBlock.enabled(c))} · allowed: ${allowed.joinToString()}\n")
        val extra = SocialBlock.extra(c)
        if (extra.isNotEmpty()) sb.append("  also blocked from the PC: ${extra.joinToString { SocialBlock.label(c, it) }}\n")
        val onPhone = SocialBlock.blockedInstalled(c)
        sb.append("  blocked apps on the phone (paused): ${if (onPhone.isEmpty()) "none" else onPhone.joinToString { SocialBlock.label(c, it) }}\n")

        val usage = runCatching { ScreenTime.usageToday(c)[ScreenTime.SNAPCHAT] ?: 0L }.getOrDefault(0L)
        sb.append("Snapchat limit: ${onOff(ScreenTime.snapLocked(c))} · ${ScreenTime.snapMinutes(c)} min/day · used today: ${ScreenTime.fmt(usage)}")
        sb.append(" · usage access: ${if (ScreenTime.hasUsageAccess(c)) "yes" else "NO (run: ${ScreenTime.ADB_USAGE})"}\n")

        val want = Prefs.privateDnsHost(c)
        val now = PrivateDns.currentHost(c)
        sb.append("Private DNS: ${want?.let { "$it (locked)" } ?: "OFF"} · Android now: ${now ?: "Automatic/off"}")
        sb.append(" · fallback: ${onOff(SmartDns.autoOn(c))}${if (SmartDns.fallbackActive(c)) " (ACTIVE on this Wi-Fi)" else ""}")
        sb.append(" · WRITE_SECURE_SETTINGS: ${if (PrivateDns.canWrite(c)) "yes" else "no (run: ${PrivateDns.ADB_GRANT})"}")
        return sb.toString()
    }

    private fun onOff(b: Boolean) = if (b) "ON" else "OFF"

    companion object {
        const val PREFIX = "com.devguard.mdm"
        const val STATUS = "STATUS"
        const val SOCIAL_BLOCK_ON = "SOCIAL_BLOCK_ON"
        const val SOCIAL_BLOCK_OFF = "SOCIAL_BLOCK_OFF"
        const val SOCIAL_ALLOW = "SOCIAL_ALLOW"
        const val SOCIAL_BLOCK = "SOCIAL_BLOCK"
        const val SNAPCHAT_LIMIT_ON = "SNAPCHAT_LIMIT_ON"
        const val SNAPCHAT_LIMIT_OFF = "SNAPCHAT_LIMIT_OFF"
        const val DNS_SET = "DNS_SET"
        const val DNS_OFF = "DNS_OFF"
        const val DNS_FALLBACK_ON = "DNS_FALLBACK_ON"
        const val DNS_FALLBACK_OFF = "DNS_FALLBACK_OFF"
        const val RELEASE = "RELEASE"

        val ACTIONS = setOf(
            STATUS, SOCIAL_BLOCK_ON, SOCIAL_BLOCK_OFF, SOCIAL_ALLOW, SOCIAL_BLOCK, SNAPCHAT_LIMIT_ON, SNAPCHAT_LIMIT_OFF,
            DNS_SET, DNS_OFF, DNS_FALLBACK_ON, DNS_FALLBACK_OFF, RELEASE,
        )

        private const val PKG_HELP = "Give the app's package name, e.g. --es pkg com.instagram.android"

        /** The ADB command for [action], shown in the app so it can be copied. */
        fun command(action: String, extras: String = ""): String =
            "adb shell am broadcast -a $PREFIX.$action -n ${BuildConfig.APPLICATION_ID}/.AdbReceiver" +
                (if (extras.isBlank()) "" else " $extras")
    }
}
