// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings

/**
 * Clean-up of features that were removed, so an updated phone doesn't keep their effects.
 *
 * 3.0 removed: the blocked-site list, search keyword blocker and Chrome rules (incl. "Allow only Chrome"), the
 * filter guard, the Blocked apps list, kiosk mode and Background apps (force stop / no background running).
 * 3.1 removed the Snapchat lock (daily limits in general became PC-locked instead).
 * [cleanup] runs from Mdm.ensureBaseline (boot, app update, dashboard): the 3.0 part runs once, the older
 * checks (VPN, NextDNS, accessibility service) are cheap and run every time.
 */
object Legacy {
    private const val DONE_V3 = "legacyV3Done"
    private const val DONE_V31 = "legacyV31Done"
    // The Snapchat lock (3.0, removed in 3.1)
    private val SNAP_KEYS = listOf("snapLimitOff", "snapLimitMin")
    private const val CHROME = "com.android.chrome"

    // Keys of removed features. Holds.migrate still reads the two blocklist keys.
    const val BLOCKED_PKGS = "blockedPkgs"
    const val HIDE_BLOCKED = "hideBlocked"
    private const val HIDDEN_BROWSERS = "hiddenBrowsers"
    private const val POLICY_BROWSERS = "policyBrowsers"

    /** Every preference of a removed feature: deleted by [cleanup], and never exported or imported (Prefs.NOT_EXPORTED). */
    val KEYS = setOf(
        "domains", "searchKeywords", "noBackgroundPkgs", BLOCKED_PKGS, "kioskPkgs", "kioskOn",
        "bgScreenOffOff", "bgLastRun", "bgLastCount", "guardOn", "guardDelayMin", "guardWaitStart", "guardWaitWhat",
        "chromeOn", "chromeSafeSites", "chromeSafeSearch", "chromeYoutube", "chromeNoIncognito", "chromeOnly",
        "stSites", POLICY_BROWSERS, HIDDEN_BROWSERS, HIDE_BLOCKED,
        "webBlock", "familyDns", // the VPN filter (removed in 2.0)
    ) + SNAP_KEYS

    fun cleanup(c: Context) {
        val m = Mdm(c)
        if (!m.isOwner || Mdm.releasing) return
        runCatching { removeLegacyVpn(c) }
        runCatching { removeNextDns(c) }
        runCatching { removeAccessibilityService(c) }
        if (!Prefs.getFlag(c, DONE_V31)) { // 3.1: Snapchat's locked limit is gone (Snapchat is un-paused at the next check)
            SNAP_KEYS.forEach { Prefs.putAny(c, it, null) }
            Prefs.setFlag(c, DONE_V31, true)
        }
        if (Prefs.getFlag(c, DONE_V3)) return

        // Chrome rules: an empty managed configuration removes the URL blocklist, SafeSearch, incognito… from every browser.
        (Prefs.getSet(c, POLICY_BROWSERS) + CHROME).forEach { runCatching { m.dpm.setApplicationRestrictions(m.admin, it, Bundle()) } }

        // Apps hidden by "Allow only Chrome" and by the Blocked apps list: unhidden unless a remaining source still wants them hidden.
        for (key in listOf(HIDDEN_BROWSERS, HIDE_BLOCKED)) {
            val pkgs = Prefs.getSet(c, key)
            Prefs.setSet(c, key, emptySet())
            pkgs.filter { Holds.owners(c, it, hide = true).isEmpty() }.forEach { p ->
                Holds.noteUnhide(p)
                runCatching { m.setHidden(p, false) }
            }
        }

        // Kiosk: no home-screen override and no lock-task apps left behind.
        runCatching { m.dpm.clearPackagePersistentPreferredActivities(m.admin, c.packageName) }
        runCatching { m.dpm.setLockTaskPackages(m.admin, arrayOf()) }

        KEYS.forEach { Prefs.putAny(c, it, null) }
        Prefs.setFlag(c, DONE_V3, true)
    }

    /**
     * R-03 (2.0): the VPN filter was removed. DeviceGuard as the always-on VPN (with lockdown on) would cut the
     * internet now that the VPN service is gone.
     */
    private fun removeLegacyVpn(c: Context) {
        val m = Mdm(c)
        if (runCatching { m.dpm.getAlwaysOnVpnPackage(m.admin) }.getOrNull() == c.packageName)
            runCatching { m.dpm.setAlwaysOnVpnPackage(m.admin, null, false) }
    }

    /**
     * NextDNS support was removed (2.1): delete its saved API key and profile ID, and move a phone still on a
     * NextDNS host to the family filter it used last (AdGuard Family if none). A direct settings write: no network.
     */
    private fun removeNextDns(c: Context) {
        if (Secrets.has(c, Prefs.NEXTDNS_KEY)) Secrets.put(c, Prefs.NEXTDNS_KEY, null)
        if (Prefs.getStr(c, Prefs.NEXTDNS_ID) != null) Prefs.setStr(c, Prefs.NEXTDNS_ID, null)
        val host = Prefs.privateDnsHost(c) ?: return
        if (!host.endsWith(".nextdns.io")) return
        val family = Prefs.getStr(c, PrivateDns.LAST_FAMILY)?.takeIf { f -> PrivateDns.PROVIDERS.any { it.host == f } }
            ?: PrivateDns.DEFAULT_HOST
        Prefs.setPrivateDnsHost(c, family)
        if (!SmartDns.fallbackActive(c)) PrivateDns.write(c, family)
    }

    /**
     * The search blocker's accessibility service was removed (2.2): banking and payment apps refuse to open while
     * a third-party accessibility service is on. Removes it from the enabled list and, when no other service is
     * left, switches accessibility off. Needs the one-time WRITE_SECURE_SETTINGS grant.
     */
    private fun removeAccessibilityService(c: Context) {
        val cr = c.contentResolver
        val me = ComponentName(c.packageName, "${c.packageName}.SearchBlockService")
        val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').filter { it.isNotBlank() }
        val others = list.filter { ComponentName.unflattenFromString(it) != me }
        if (others.size == list.size) return // not on
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
        if (others.isEmpty()) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
    }
}
