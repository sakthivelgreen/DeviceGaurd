// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** PIN gate + tile dashboard. */
class MainActivity : AppCompatActivity() {

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        Session.touch()
    }

    private fun render() {
        when {
            !Prefs.hasPin(this) -> pinScreen(setup = true)
            !Session.valid() -> pinScreen(setup = false)
            else -> dashboard()
        }
    }

    // ---------------------------------------------------------------- PIN

    private fun pinScreen(setup: Boolean) = scrollPage(null) {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(64), dp(24), dp(24))
        val box = FrameLayout(context).apply { background = roundedBg(Palette.BLUE, 28) }
        box.addView(ImageView(context).apply { setImageResource(R.drawable.ic_lock); setColorFilter(Color.WHITE) },
            FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        addView(box, LinearLayout.LayoutParams(dp(88), dp(88)).apply { bottomMargin = dp(20) })
        text(if (setup) "Create admin PIN" else "DeviceGuard MDM", 24f, bold = true).gravity = Gravity.CENTER
        text(
            if (setup) "${Prefs.PIN_MIN}–${Prefs.PIN_MAX} digits. Every setting is protected by it." else "This device is managed. Enter the admin PIN.",
            14f,
        ).apply { gravity = Gravity.CENTER; alpha = 0.7f }

        card {
            val p1 = pinField(if (setup) "New PIN" else "PIN")
            addView(p1)
            val p2 = if (setup) pinField("Confirm PIN").also { addView(it) } else null
            button(if (setup) "Save PIN" else "Unlock") {
                val a = p1.text.toString()
                if (setup) {
                    val problem = Prefs.pinProblem(a, p2!!.text.toString())
                    if (problem != null) toast(problem) else {
                        Prefs.setPin(this@MainActivity, a); Session.unlockNow()
                        showRecoveryCodeDialog(Prefs.newRecoveryCode(this@MainActivity)) { render() }
                    }
                } else if (!unlockWithPin(a) { render() }) p1.text.clear()
            }
            if (!setup) button("Forgot PIN?", outlined = true) { forgotPin() }
        }
        text("by ${getString(R.string.author)}", 12f).apply { gravity = Gravity.CENTER; alpha = 0.5f }
    }

    // ------------------------------------------------------- PIN recovery

    private fun forgotPin() {
        MaterialAlertDialogBuilder(this).setTitle("Forgot PIN?")
            .setItems(arrayOf("Use my recovery code", "Reset from the PC (ADB)")) { _, i ->
                if (i == 0) recoverWithCode() else pcResetHelpDialog()
            }.show()
    }

    private fun recoverWithCode() {
        if (!Prefs.hasRecovery(this)) {
            toast("No recovery code was set up. Use the PC reset instead.")
            pcResetHelpDialog(); return
        }
        val e = EditText(this).apply {
            hint = "XXXX-XXXX-XXXX-XXXX"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        MaterialAlertDialogBuilder(this).setTitle("Enter recovery code").setView(padded(e))
            .setPositiveButton("Reset PIN") { _, _ ->
                val err = Session.tryRecovery(this, e.text.toString())
                if (err == null) {
                    Session.resetCredentials(this) // PIN + authenticator lock removed
                    toast("Recovery code accepted. Create a new PIN.")
                    render()
                } else toast(err)
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------- dashboard

    private fun dashboard() {
        val m = Mdm(this)
        // Self-protection, branding and the guard service are re-applied each time, off the main thread (P-01):
        // they are system writes that don't change what this page shows.
        inBackground({ m.ensureBaseline(); GuardService.refresh(applicationContext) })

        // About 4 quick system reads; everything else here comes from preferences.
        val owner = m.isOwner
        val activeRestrictions = m.activeRestrictionCount()
        val dnsHost = Prefs.privateDnsHost(this) // set from the PC
        val socialOn = SocialBlock.enabled(this)
        val snapOn = ScreenTime.snapLocked(this)

        scrollPage("DeviceGuard", subtitle = "MDM · by ${getString(R.string.author)}") {
            statusCard(
                ok = owner,
                headline = if (owner) "Device protected" else "Setup needed",
                detail = if (owner) "Device Owner · full control active" else "Not Device Owner: controls are disabled",
                pills = listOf(
                    "Social block ${if (socialOn) "ON" else "off"}",
                    "Snapchat ${if (snapOn) "${ScreenTime.snapMinutes(context)} min" else "no limit"}",
                    "DNS ${if (dnsHost != null) "ON" else "off"}",
                    "$activeRestrictions restrictions",
                ),
            )
            if (!Prefs.hasRecovery(context)) card {
                text("🔑 No recovery code yet", 15f, bold = true, color = Palette.ORANGE)
                text("If you forget the PIN, a recovery code lets you reset it on the phone. Create one now and keep it safe.", 13f)
                button("Create recovery code") { showRecoveryCodeDialog(Prefs.newRecoveryCode(this@MainActivity)) { render() } }
            }
            if (!owner) card {
                text("Make this app Device Owner from a PC (the phone must have no accounts):", 13f)
                text("adb shell dpm set-device-owner $packageName/.AdminReceiver", 12f, bold = true).setTextIsSelectable(true)
                text("Full steps: README.md §6", 12f).alpha = 0.6f
            }

            section("Manage")
            tileGrid(listOf(
                Tile("Apps", R.drawable.ic_apps, Palette.BLUE, if (Prefs.approvalMode(context)) "Approval on" else "Control apps") {
                    open(AppsActivity::class.java)
                },
                Tile("Social apps", R.drawable.ic_lock, if (socialOn) Palette.GREEN else Palette.RED, if (socialOn) "🔒 Blocked" else "⚠ Block off") {
                    open(SocialActivity::class.java)
                },
                Tile("Websites", R.drawable.ic_web, if (dnsHost != null) Palette.GREEN else Palette.RED, if (dnsHost != null) "🔒 Private DNS" else "⚠ No filter") {
                    open(WebActivity::class.java)
                },
                Tile("Screen time", R.drawable.ic_kiosk, Palette.INDIGO,
                    if (snapOn) "🔒 Snapchat ${ScreenTime.snapMinutes(context)} min" else "${ScreenTime.limits(context).size} limits") {
                    open(ScreenTimeActivity::class.java)
                },
                Tile("Restrictions", R.drawable.ic_tune, Palette.PURPLE, "$activeRestrictions active") {
                    open(RestrictionsActivity::class.java)
                },
                Tile("Bloatware", R.drawable.ic_delete, Palette.PINK, "Clean up") {
                    open(BloatActivity::class.java)
                },
                Tile("Settings", R.drawable.ic_key, Palette.SLATE, if (Totp.enabled(context)) "2FA on" else "PIN, backup") {
                    open(SettingsActivity::class.java)
                },
            ))

            section("Quick actions")
            tileGrid(listOf(
                Tile("Lock now", R.drawable.ic_lock, Palette.INDIGO, enabled = owner) { act { m.dpm.lockNow() } },
                Tile("Reboot", R.drawable.ic_restart, Palette.INDIGO, enabled = owner) {
                    confirm("Reboot?", "The phone will restart now.", "Reboot") { act { m.dpm.reboot(m.admin) } }
                },
                Tile("Lock panel", R.drawable.ic_exit, Palette.SLATE) { Session.lock(); render() },
            ))
            button("Danger zone", outlined = true) { dangerZone(m) }.apply {
                setTextColor(Palette.RED)
                strokeColor = android.content.res.ColorStateList.valueOf(Palette.RED)
                (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
            }
        }
    }

    private fun open(cls: Class<*>) = startActivity(Intent(this, cls))

    private fun dangerZone(m: Mdm) {
        MaterialAlertDialogBuilder(this).setTitle("Danger zone")
            .setItems(arrayOf("Remove Device Owner (from the PC)", "Factory reset this phone")) { _, i ->
                if (i == 0) releaseHelp() else wipe(m)
            }.show()
    }

    /**
     * Since 3.0, releasing every control is PC-only like the social media block, Snapchat limit and Private DNS
     * (otherwise the PIN alone would undo all of them).
     */
    private fun releaseHelp() {
        val col = column()
        col.text("Removing Device Owner releases every control (social media block, Snapchat limit, Private DNS, restrictions, paused apps). " +
            "It can only be done from the PC. Connect the phone (USB debugging on) and run:", 14f)
        col.commandRow("Release everything and remove Device Owner:", AdbReceiver.command(AdbReceiver.RELEASE))
        col.text("Making it Device Owner again later needs a phone with no accounts (README §6).", 12f).alpha = 0.6f
        MaterialAlertDialogBuilder(this).setTitle("Remove Device Owner").setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("OK", null).show()
    }

    private fun wipe(m: Mdm) {
        if (!m.isOwner) { toast("Device Owner required"); return }
        val e = EditText(this).apply { hint = "Type WIPE" }
        MaterialAlertDialogBuilder(this)
            .setTitle("Erase everything?")
            .setMessage("ALL data on this phone will be erased. This cannot be undone.")
            .setView(padded(e))
            .setPositiveButton("Erase") { _, _ ->
                if (e.text.toString() == "WIPE") act {
                    if (Build.VERSION.SDK_INT >= 34) m.dpm.wipeDevice(0) else @Suppress("DEPRECATION") m.dpm.wipeData(0)
                } else toast("Not confirmed")
            }
            .setNegativeButton("Cancel", null).show()
    }
}
