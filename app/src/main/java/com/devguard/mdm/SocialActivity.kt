// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.os.Handler
import android.os.Looper

/**
 * Social media block, read-only: what's blocked now. Nothing can be changed here; the PC changes it
 * (AdbReceiver), and the commands are listed at the bottom so they can be copied. Redraws while open when the
 * PC changes the block or an app is paused.
 */
class SocialActivity : BaseActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val reload = Runnable { if (!isFinishing && !isDestroyed) load() }
    private val prefsWatch = OnSharedPreferenceChangeListener { _, key ->
        if (key in WATCHED) {
            handler.removeCallbacks(reload)
            handler.postDelayed(reload, 200) // one redraw for several changes in a row
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        Prefs.watch(this, prefsWatch)
        load()
    }

    override fun onPause() {
        Prefs.unwatch(this, prefsWatch)
        handler.removeCallbacks(reload)
        super.onPause()
    }

    private companion object {
        val WATCHED = SocialBlock.KEYS + Hold.SUSPEND_SOCIAL.key
    }

    /** [onPhone]: blocked apps on this phone -> paused now. [blocked]: names of every app on the list. */
    private data class State(val owner: Boolean, val on: Boolean, val onPhone: List<Pair<String, Boolean>>, val allowed: List<String>, val blocked: List<String>)

    /** Checking ~45 packages: off the main thread. */
    private fun load() = inBackground({
        val paused = Holds.get(this, Hold.SUSPEND_SOCIAL)
        State(
            Mdm(this).isOwner,
            SocialBlock.enabled(this),
            SocialBlock.blockedInstalled(this).map { SocialBlock.label(this, it) to (it in paused) },
            SocialBlock.allowed(this).map { SocialBlock.label(this, it) }.sortedBy { it.lowercase() },
            SocialBlock.blockList(this).map { SocialBlock.label(this, it) }.sortedBy { it.lowercase() },
        )
    }) { render(it) }

    private fun render(s: State) = scrollPage("Social apps", back = true, subtitle = if (s.on) "Block is ON" else "Block is OFF") {
        if (!s.owner) card { text("⚠️ Device Owner required", 14f, bold = true, color = Palette.ORANGE) }
        statusCard(
            ok = s.on && s.owner,
            headline = if (s.on) "Social media blocked" else "Social media block is off",
            detail = "🔒 Locked: can only be changed from the PC (ADB)",
            pills = listOf("${s.blocked.size} apps on the list") + (if (s.allowed.isNotEmpty()) listOf("${s.allowed.size} allowed from the PC") else emptyList()),
        )

        card("How it works") {
            text(
                if (s.on) "Apps on the blocked list can't be installed: if one is installed from the Play Store or anywhere else, DeviceGuard " +
                    "removes it straight away. Ones that were already on the phone are paused (they can't be opened, their data is kept)."
                else "The block was turned off from the PC: every app can be installed and opened. When it's turned on again, apps on the " +
                    "list are paused, and new installs of them are removed.",
                13f,
            )
            if (s.allowed.isNotEmpty()) text("Allowed from the PC: ${s.allowed.joinToString(" · ")}", 13f)
        }

        if (s.on) card("Blocked apps on this phone (${s.onPhone.size})") {
            if (s.onPhone.isEmpty()) text("None.", 13f).alpha = 0.6f
            s.onPhone.forEach { (name, paused) -> text("⛔  $name  ·  ${if (paused) "paused" else "not paused"}", 15f) }
        }

        card(if (s.on) "Blocked list (${s.blocked.size})" else "Blocked when the block is on (${s.blocked.size})") {
            text(s.blocked.joinToString(" · "), 13f).alpha = 0.8f
            text("Any other app can be added from the PC.", 12f).alpha = 0.6f
        }

        card("Change from the PC (ADB)") {
            text("USB debugging on, phone connected. Tap a command to copy it.", 12f).alpha = 0.7f
            commandRow("Allow (unblock) one app:", AdbReceiver.command(AdbReceiver.SOCIAL_ALLOW, "--es pkg com.instagram.android"))
            commandRow("Block one app (again):", AdbReceiver.command(AdbReceiver.SOCIAL_BLOCK, "--es pkg com.instagram.android"))
            commandRow("Turn the whole block off:", AdbReceiver.command(AdbReceiver.SOCIAL_BLOCK_OFF))
            commandRow("Turn it back on:", AdbReceiver.command(AdbReceiver.SOCIAL_BLOCK_ON))
            commandRow("Show the current state:", AdbReceiver.command(AdbReceiver.STATUS))
        }
    }
}
