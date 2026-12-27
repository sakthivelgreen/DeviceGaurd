// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * Blocked apps, and the Tor block. Both can only be loosened from the PC ([AdbReceiver]).
 *
 *  - Block app: from Apps (tap an app, or paste a Play Store link), or from the PC. An app on the phone is paused
 *    (can't be opened, its data is kept); one that gets installed later is uninstalled at once. Only the PC unblocks it.
 *  - Tor (on by default): the Tor Project's apps (Tor Browser, Orbot, Tor VPN) are uninstalled when they are
 *    installed; ones already on the phone, and any other app that carries Tor's engine, are paused.
 *
 * Separate from the social media block: turning that off doesn't open these apps.
 */
object AppBlock {
    private const val K_APPS = "pcBlockedApps"
    private const val K_TOR_OFF = "torBlockOff" // default: Tor blocked
    val KEYS = setOf(K_APPS, K_TOR_OFF)

    fun apps(c: Context): Set<String> = Prefs.getSet(c, K_APPS)
    fun torBlocked(c: Context) = !Prefs.getFlag(c, K_TOR_OFF)
    fun active(c: Context) = !Mdm.releasing && (torBlocked(c) || apps(c).isNotEmpty())

    // ---------------------------------------------------------------- finding Tor

    /** An app made by the Tor Project, or Orfox (the old Tor browser). Pure (unit-tested). */
    fun isTorPackage(pkg: String) = pkg == "org.torproject" || pkg.startsWith("org.torproject.") || pkg == "info.guardianproject.orfox"

    /** Is this file inside an APK Tor's engine (C Tor, or its Rust versions)? "libtorrent…" isn't. Pure (unit-tested). */
    fun isTorLibrary(entry: String) = TOR_LIB.matches(entry)
    private val TOR_LIB = Regex("lib/[^/]+/lib(tor|arti|onionmasq)([-_][^/]*)?\\.so", RegexOption.IGNORE_CASE)

    /** package → (last update, carries Tor): an APK is only read again after the app was updated. */
    private val scanned = ConcurrentHashMap<String, Pair<Long, Boolean>>()

    fun hasTor(c: Context, pkg: String): Boolean {
        if (isTorPackage(pkg)) return true
        val info = runCatching { c.packageManager.getPackageInfo(pkg, 0) }.getOrNull() ?: return false
        val app = info.applicationInfo ?: return false
        if (Apps.isSystem(app) || pkg == c.packageName) return false
        scanned[pkg]?.let { (at, tor) -> if (at == info.lastUpdateTime) return tor }
        val apks = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()
        val tor = apks.any { apk ->
            runCatching { ZipFile(apk).use { z -> z.entries().asSequence().any { isTorLibrary(it.name) } } }.getOrDefault(false)
        }
        scanned[pkg] = info.lastUpdateTime to tor
        return tor
    }

    /** Tor apps on the phone (reads the APKs of new apps: off the main thread). */
    fun torInstalled(c: Context): List<String> = Apps.packages(c).filter { SocialBlock.isInstalled(c, it) && hasTor(c, it) }

    // ---------------------------------------------------------------- changes

    /** Blocks [pkg], from the phone or the PC. Returns null, or why it can't be blocked. */
    fun block(c: Context, pkg: String): String? {
        AppControl.protectedReason(c, pkg)?.let { return it }
        if (SocialBlock.isInstalled(c, pkg) && !Holds.set(c, Hold.SUSPEND_BLOCKED, pkg, true)) return "Android doesn't allow pausing this app"
        Prefs.updateSet(c, K_APPS) { it + pkg }
        GuardService.refresh(c)
        return null
    }

    /** PC only. Returns a message for the PC. */
    fun unblock(c: Context, pkg: String): String {
        val was = pkg in apps(c)
        Prefs.updateSet(c, K_APPS) { it - pkg }
        sweep(c)
        val name = SocialBlock.label(c, pkg)
        val still = Holds.describe(c, pkg, hide = false)
        return when {
            torBlocked(c) && hasTor(c, pkg) -> "$name carries Tor, so it stays blocked. Turn the Tor block off to open it (TOR_BLOCK_OFF)."
            !was -> "$name ($pkg) isn't on the blocked apps list."
            still.isNotEmpty() -> "$name ($pkg) is unblocked, but still paused by: $still."
            else -> "$name ($pkg) is unblocked."
        }
    }

    /** PC only. Returns a message for the PC. */
    fun setTor(c: Context, on: Boolean): String {
        Prefs.setFlag(c, K_TOR_OFF, !on)
        sweep(c)
        GuardService.refresh(c)
        if (!on) return "Tor block OFF. Paused Tor apps can be opened again."
        val found = torInstalled(c).map { SocialBlock.label(c, it) }
        return "Tor block ON." + if (found.isEmpty()) " No Tor app is on the phone." else " Paused: ${found.joinToString()}."
    }

    // ---------------------------------------------------------------- enforcement

    /** Makes the pauses match the lists. Other pauses (yours, screen time, social) are untouched. */
    @Synchronized
    fun sweep(c: Context) {
        if (!Mdm(c).isOwner || Mdm.releasing) return
        val want = apps(c).filter { SocialBlock.isInstalled(c, it) }.toMutableSet()
        if (torBlocked(c)) want += torInstalled(c)
        val current = Holds.get(c, Hold.SUSPEND_BLOCKED)
        val add = want - current
        val failed = Holds.set(c, Hold.SUSPEND_BLOCKED, add, true).toSet()
        Holds.set(c, Hold.SUSPEND_BLOCKED, current - want, false)
        (add - failed).forEach { notifyPaused(c, it) }
    }

    /** Called by GuardService for every package added. Returns true if the app was uninstalled. */
    fun onInstalled(c: Context, pkg: String, replacing: Boolean): Boolean {
        if (!active(c) || !Mdm(c).isOwner) return false
        val tor = torBlocked(c) && hasTor(c, pkg)
        if (!tor && pkg !in apps(c)) return false
        // An app that only carries Tor's engine (a wallet, a messenger) is paused, not removed.
        if ((pkg in apps(c) || isTorPackage(pkg)) && !replacing && !Holds.recentlyUnhidden(pkg)) {
            val name = SocialBlock.label(c, pkg)
            runCatching { AppControl.uninstall(c, pkg) } // a failure shows its own notification
            Notify.post(c, Channel.BLOCKED, ("blk$pkg").hashCode(), "$name is not allowed",
                (if (pkg in apps(c)) "It's a blocked app" else "Tor is blocked on this phone") + ", so it was removed. Only the PC can unblock it.")
            return true
        }
        // A new install starts un-paused, even if the list still says paused from before: always apply it again.
        val was = pkg in Holds.get(c, Hold.SUSPEND_BLOCKED)
        if (Holds.set(c, Hold.SUSPEND_BLOCKED, pkg, true) && !(was && replacing)) notifyPaused(c, pkg)
        return false
    }

    private fun notifyPaused(c: Context, pkg: String) = Notify.post(
        c, Channel.BLOCKED, ("blk$pkg").hashCode(), "${SocialBlock.label(c, pkg)} is blocked",
        (if (pkg in apps(c)) "It was paused (its data is kept)." else "Tor is blocked on this phone, so it was paused (its data is kept).") + " Only the PC can unblock it.",
    )

    /** For STATUS: one line, then one line per app: "  <package> (<name>) · paused | not on the phone [· Tor]". */
    fun status(c: Context): String {
        val list = apps(c)
        val tor = torInstalled(c).toSet()
        val paused = Holds.get(c, Hold.SUSPEND_BLOCKED)
        val shown = (list + if (torBlocked(c)) tor else emptySet()).sorted()
        return "Blocked apps: ${list.size} · Tor block: ${if (torBlocked(c)) "ON" else "OFF"}\n" + shown.joinToString("") { p ->
            val state = if (!SocialBlock.isInstalled(c, p)) "not on the phone" else if (p in paused) "paused" else "NOT paused"
            "  $p (${SocialBlock.label(c, p)}) · $state${if (p in tor) " · Tor" else ""}${if (p in list) "" else " · not on the list"}\n"
        }
    }
}
