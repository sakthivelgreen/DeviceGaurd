// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

/**
 * Social media block, read-only: what's blocked and allowed. Nothing can be changed here; the PC changes it
 * (AdbReceiver), and the commands are listed at the bottom so they can be copied.
 */
class SocialActivity : BaseActivity() {

    override fun onResume() {
        super.onResume()
        if (!isFinishing) load()
    }

    private data class State(val owner: Boolean, val on: Boolean, val onPhone: List<String>, val allowed: List<String>, val extra: List<String>)

    /** Checking ~45 packages: off the main thread. */
    private fun load() = inBackground({
        State(
            Mdm(this).isOwner,
            SocialBlock.enabled(this),
            SocialBlock.blockedInstalled(this),
            SocialBlock.allowed(this).map { SocialBlock.label(this, it) }.sorted(),
            SocialBlock.extra(this).map { SocialBlock.label(this, it) }.sorted(),
        )
    }) { render(it) }

    private fun render(s: State) = scrollPage("Social apps", back = true, subtitle = if (s.on) "Blocked except WhatsApp & Snapchat" else "Block is OFF") {
        if (!s.owner) card { text("⚠️ Device Owner required", 14f, bold = true, color = Palette.ORANGE) }
        statusCard(
            ok = s.on && s.owner,
            headline = if (s.on) "Social media blocked" else "Social media block is off",
            detail = "🔒 Locked: can only be changed from the PC (ADB)",
            pills = listOf("Allowed: WhatsApp, Snapchat") + (if (s.allowed.isNotEmpty()) listOf("+${s.allowed.size} allowed from PC") else emptyList()),
        )

        card("How it works") {
            text(
                "Social media apps can't be installed: if one is installed from the Play Store or anywhere else, DeviceGuard removes it " +
                    "straight away. Blocked apps that were already on the phone are paused (they can't be opened, their data is kept). " +
                    "WhatsApp and Snapchat are allowed (give them a daily limit in Screen time if you like).",
                13f,
            )
        }

        card("Blocked apps on this phone (${s.onPhone.size})") {
            if (s.onPhone.isEmpty()) text("None.", 13f).alpha = 0.6f
            s.onPhone.forEach { text("⛔  ${SocialBlock.label(context, it)}  ·  paused", 15f) }
        }

        card("Allowed") {
            (SocialBlock.EXCEPTIONS.values.toList() + s.allowed).forEach { text("✅  $it", 15f) }
        }

        card("Blocked list") {
            text((SocialBlock.APPS.values + s.extra).sorted().joinToString(" · "), 13f).alpha = 0.8f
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
