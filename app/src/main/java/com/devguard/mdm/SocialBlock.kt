// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * Social media block: every social media app except WhatsApp and Snapchat is blocked. On by default.
 *
 *  - A blocked app that gets INSTALLED (Play Store, APK, anything) is uninstalled straight away.
 *  - A blocked app that is already on the phone (when the block starts, or after an update / unhide) is
 *    paused (suspended): it can't be opened, but its data is kept, so allowing it again restores it as it was.
 *
 * Nothing here can be changed in the app. Only the PC can change it, through [AdbReceiver]:
 * turn the whole block on/off, allow one app, or block one app (also apps that aren't on the built-in list).
 */
object SocialBlock {
    const val WHATSAPP = "com.whatsapp"
    const val SNAPCHAT = "com.snapchat.android"

    /** Allowed unless the PC blocks them (they're simply not on the built-in list). */
    val EXCEPTIONS = linkedMapOf(WHATSAPP to "WhatsApp", SNAPCHAT to "Snapchat")

    /** Built-in list of social media apps: package -> name. WhatsApp and Snapchat must never be added here. */
    val APPS: Map<String, String> = linkedMapOf(
        "com.instagram.android" to "Instagram",
        "com.instagram.lite" to "Instagram Lite",
        "com.instagram.barcelona" to "Threads",
        "com.facebook.katana" to "Facebook",
        "com.facebook.lite" to "Facebook Lite",
        "com.facebook.orca" to "Messenger",
        "com.facebook.mlite" to "Messenger Lite",
        "com.twitter.android" to "X (Twitter)",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.zhiliaoapp.musically.go" to "TikTok Lite",
        "com.ss.android.ugc.trill" to "TikTok (Asia)",
        "com.reddit.frontpage" to "Reddit",
        "com.pinterest" to "Pinterest",
        "com.linkedin.android" to "LinkedIn",
        "com.tumblr" to "Tumblr",
        "com.discord" to "Discord",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram (web version)",
        "org.thunderdog.challegram" to "Telegram X",
        "in.mohalla.sharechat" to "ShareChat",
        "in.mohalla.video" to "Moj",
        "com.eterno.shortvideos" to "Josh",
        "io.chingari.app" to "Chingari",
        "com.next.innovation.takatak" to "MX TakaTak",
        "com.roposo.android" to "Roposo",
        "com.koo.app" to "Koo",
        "video.like" to "Likee",
        "sg.bigo.live" to "Bigo Live",
        "com.sgiggle.production" to "Tango",
        "com.bd.nproject" to "Lemon8",
        "com.bereal.ft" to "BeReal",
        "xyz.blueskyweb.app" to "Bluesky",
        "org.joinmastodon.android" to "Mastodon",
        "com.quora.android" to "Quora",
        "com.vkontakte.android" to "VK",
        "com.tencent.mm" to "WeChat",
        "jp.naver.line.android" to "LINE",
        "kik.android" to "Kik",
        "com.clubhouse.app" to "Clubhouse",
        "com.bsb.hike" to "Hike",
        "com.yellw.yellowapp" to "Yubo",
        "tv.twitch.android.app" to "Twitch",
    )

    // Settings, changed only by AdbReceiver (never exported or imported: Prefs.NOT_EXPORTED).
    private const val K_OFF = "socialBlockOff"     // default: block ON
    const val K_ALLOWED = "socialAllowed"          // apps allowed from the PC
    const val K_EXTRA = "socialExtra"              // apps blocked from the PC that aren't on the built-in list
    val KEYS = setOf(K_OFF, K_ALLOWED, K_EXTRA)

    fun enabled(c: Context) = !Prefs.getFlag(c, K_OFF)
    fun active(c: Context) = enabled(c) && !Mdm.releasing
    fun allowed(c: Context): Set<String> = Prefs.getSet(c, K_ALLOWED)
    fun extra(c: Context): Set<String> = Prefs.getSet(c, K_EXTRA)

    /** The blocked set, pure (unit-tested): built-in + extra, minus allowed, never DeviceGuard itself. */
    fun blockedSet(builtIn: Set<String>, extra: Set<String>, allowed: Set<String>, self: String): Set<String> =
        (builtIn + extra) - allowed - self

    /** Every package that is blocked while the block is on. */
    fun blockList(c: Context): Set<String> = blockedSet(APPS.keys, extra(c), allowed(c), c.packageName)

    /** WhatsApp and Snapchat unless the PC blocked them, plus the apps allowed from the PC. */
    fun allowedNow(c: Context): List<String> = (EXCEPTIONS.keys + allowed(c)).filter { it !in extra(c) }

    fun isBlocked(c: Context, pkg: String) = active(c) && pkg in blockList(c)

    fun label(c: Context, pkg: String): String = APPS[pkg] ?: EXCEPTIONS[pkg] ?: Apps.label(c, pkg)

    fun isInstalled(c: Context, pkg: String) = runCatching {
        (c.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_INSTALLED) != 0
    }.getOrDefault(false)

    private fun isSystem(c: Context, pkg: String) = runCatching {
        (c.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
    }.getOrDefault(false)

    /** Blocked apps that are on the phone now (for the screen and the PC status). */
    fun blockedInstalled(c: Context): List<String> =
        if (!active(c)) emptyList() else blockList(c).filter { isInstalled(c, it) }.sortedBy { label(c, it).lowercase() }

    /** Accepts a package name or a Play Store link (…details?id=com.example.app). */
    fun parse(input: String): String? {
        val s = input.trim()
        val fromUrl = Regex("[?&]id=([A-Za-z0-9_.]+)").find(s)?.groupValues?.get(1)
        val p = (fromUrl ?: s).trim()
        return if (Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$").matches(p)) p else null
    }

    // ---------------------------------------------------------------- PC (ADB) changes

    fun setEnabled(c: Context, on: Boolean): String {
        Prefs.setFlag(c, K_OFF, !on)
        sweep(c)
        GuardService.refresh(c)
        return if (on) "Social media block ON (${blockList(c).size} apps on the list)."
        else "Social media block OFF. Paused social apps can be opened again."
    }

    /** Allows [pkg] (unblock). Returns a message for the PC. */
    fun allow(c: Context, pkg: String): String {
        Prefs.updateSet(c, K_ALLOWED) { it + pkg }
        Prefs.updateSet(c, K_EXTRA) { it - pkg }
        sweep(c)
        return "${label(c, pkg)} ($pkg) is allowed."
    }

    /** Blocks [pkg] (again). Apps that are installed are paused, not removed. Returns a message for the PC. */
    fun block(c: Context, pkg: String): String {
        if (pkg == c.packageName) return "DeviceGuard can't block itself."
        Prefs.updateSet(c, K_ALLOWED) { it - pkg }
        if (pkg !in APPS) Prefs.updateSet(c, K_EXTRA) { it + pkg }
        sweep(c)
        GuardService.refresh(c)
        val state = if (!enabled(c)) " (the social media block is OFF: it applies when the block is turned on)"
        else if (isInstalled(c, pkg)) " It's installed, so it's paused now (its data is kept)." else ""
        return "${label(c, pkg)} ($pkg) is blocked.$state"
    }

    // ---------------------------------------------------------------- enforcement

    /**
     * Makes the pauses match the block: installed blocked apps are paused, apps that are no longer blocked
     * (allowed from the PC, or the block turned off) are released. Other pauses (yours, screen time) are untouched.
     */
    @Synchronized
    fun sweep(c: Context) {
        if (!Mdm(c).isOwner) return
        val want = if (active(c)) blockList(c).filter { isInstalled(c, it) }.toSet() else emptySet()
        val current = Holds.get(c, Hold.SUSPEND_SOCIAL)
        val add = want - current
        val failed = Holds.set(c, Hold.SUSPEND_SOCIAL, add, true).toSet()
        Holds.set(c, Hold.SUSPEND_SOCIAL, current - want, false)
        (add - failed).forEach { notifyPaused(c, it) }
    }

    /**
     * Called by GuardService for every package added. A new install of a blocked app is uninstalled; an update,
     * a system app or an app that was just unhidden is paused instead (its data is kept). Returns true if blocked.
     */
    fun onInstalled(c: Context, pkg: String, replacing: Boolean): Boolean {
        if (!isBlocked(c, pkg)) return false
        if (!Mdm(c).isOwner) return false
        if (replacing || isSystem(c, pkg) || Holds.recentlyUnhidden(pkg)) {
            val wasPaused = pkg in Holds.get(c, Hold.SUSPEND_SOCIAL)
            if (Holds.set(c, Hold.SUSPEND_SOCIAL, pkg, true) && !wasPaused) notifyPaused(c, pkg)
        } else {
            val name = label(c, pkg)
            runCatching { AppControl.uninstall(c, pkg) } // a failure shows its own notification
            Notify.post(c, Channel.BLOCKED, ("blk$pkg").hashCode(), "$name is not allowed",
                "It's on the blocked list, so it was removed. Only the PC can allow it.")
        }
        return true
    }

    private fun notifyPaused(c: Context, pkg: String) =
        Notify.post(c, Channel.BLOCKED, ("blk$pkg").hashCode(), "${label(c, pkg)} is blocked",
            "It's on the blocked list, so it was paused (its data is kept). Only the PC can allow it.")
}
