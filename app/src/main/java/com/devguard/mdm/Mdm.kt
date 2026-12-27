// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.Manifest
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.UserManager

class AdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        Mdm(context).ensureBaseline()
        // The social media block and the Private DNS default start right away (not only when the app is opened).
        runCatching { GuardService.refresh(context) }
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Disabling DeviceGuard MDM removes all protections on this device."
}

data class Restriction(val key: String, val title: String, val note: String? = null, val danger: Boolean = false)

val RESTRICTION_GROUPS: List<Pair<String, List<Restriction>>> = listOf(
    "Protection" to listOf(
        Restriction(UserManager.DISALLOW_FACTORY_RESET, "Block factory reset", "Reset from Settings is disabled"),
        Restriction(UserManager.DISALLOW_SAFE_BOOT, "Block safe mode", "Stops booting into safe mode to get around controls"),
        Restriction(UserManager.DISALLOW_ADD_USER, "Block adding users / guest"),
        Restriction("no_add_private_profile", "Block Private Space", "Private Space breaks the Private DNS filter (unaffiliated user)"),
        Restriction("no_add_clone_profile", "Block App Clone", "App Clone breaks the Private DNS filter (unaffiliated user)"),
        Restriction(UserManager.DISALLOW_ADD_MANAGED_PROFILE, "Block work profile"),
        Restriction(UserManager.DISALLOW_MODIFY_ACCOUNTS, "Block adding or removing accounts", "Sign in to your Google account BEFORE turning this on"),
        Restriction(UserManager.DISALLOW_APPS_CONTROL, "Block app settings changes", "Users can't clear data, force stop or disable apps"),
        Restriction(
            UserManager.DISALLOW_DEBUGGING_FEATURES, "Block Developer options & USB debugging",
            "You will lose ADB access, so the social media block, the daily limits and Private DNS can't be changed until " +
                "this is turned off again here.", danger = true,
        ),
    ),
    "Apps" to listOf(
        Restriction(UserManager.DISALLOW_INSTALL_APPS, "Block all app installs", "Includes Play Store and ADB installs"),
        Restriction(UserManager.DISALLOW_UNINSTALL_APPS, "Block all app uninstalls"),
        Restriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, "Block APK sideloading", "Only Play Store installs allowed"),
    ),
    "Network" to listOf(
        Restriction(UserManager.DISALLOW_CONFIG_WIFI, "Lock Wi-Fi settings"),
        Restriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, "Lock mobile network settings"),
        Restriction(UserManager.DISALLOW_CONFIG_TETHERING, "Block hotspot & tethering"),
        Restriction(UserManager.DISALLOW_CONFIG_BLUETOOTH, "Lock Bluetooth settings"),
        Restriction(UserManager.DISALLOW_CONFIG_VPN, "Lock VPN settings", "Recommended: stops VPN apps from getting around the Private DNS filter"),
        // "Lock Private DNS" isn't listed: it follows the filter set from the PC (on while a filter is set).
    ),
    "Device" to listOf(
        Restriction(UserManager.DISALLOW_USB_FILE_TRANSFER, "Block USB file transfer"),
        Restriction(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA, "Block SD card / USB storage"),
        Restriction(UserManager.DISALLOW_CONFIG_DATE_TIME, "Lock date & time"),
        Restriction(UserManager.DISALLOW_CONFIG_LOCATION, "Lock location settings"),
        Restriction(UserManager.DISALLOW_OUTGOING_CALLS, "Block outgoing calls"),
        Restriction(UserManager.DISALLOW_SMS, "Block SMS"),
    ),
)

/** Thin wrapper over DevicePolicyManager for this app's admin component. */
class Mdm(private val c: Context) {
    val dpm: DevicePolicyManager = c.getSystemService(DevicePolicyManager::class.java)
    val admin = ComponentName(c, AdminReceiver::class.java)
    val pkg: String = c.packageName

    /** A system call each time: read it once per screen (`val owner = m.isOwner`), not per row. */
    val isOwner: Boolean get() = dpm.isDeviceOwnerApp(pkg)

    // Reads below are ONE system call each (P-01). They don't ask isOwner first: Android refuses these calls
    // when we aren't Device Owner, and runCatching turns that refusal into "no".

    /** Every user restriction this app has set, in one call. Empty when not Device Owner. */
    fun restrictions(): Bundle = runCatching { dpm.getUserRestrictions(admin) }.getOrDefault(Bundle.EMPTY)
    /** One restriction. To check several, read [restrictions] once instead. */
    fun hasRestriction(key: String) = restrictions().getBoolean(key)
    fun activeRestrictionCount(r: Bundle = restrictions()) = RESTRICTION_GROUPS.sumOf { g -> g.second.count { r.getBoolean(it.key) } }
    fun setRestriction(key: String, on: Boolean) {
        if (on) dpm.addUserRestriction(admin, key) else dpm.clearUserRestriction(admin, key)
    }

    fun isHidden(p: String) = runCatching { dpm.isApplicationHidden(admin, p) }.getOrDefault(false)
    fun setHidden(p: String, on: Boolean): Boolean = dpm.setApplicationHidden(admin, p, on)

    fun isSuspended(p: String) = runCatching { dpm.isPackageSuspended(admin, p) }.getOrDefault(false)
    /** Returns the packages that could NOT be changed. */
    fun setSuspended(p: Collection<String>, on: Boolean): List<String> =
        dpm.setPackagesSuspended(admin, p.toTypedArray(), on).toList()

    fun isUninstallBlocked(p: String) = runCatching { dpm.isUninstallBlocked(admin, p) }.getOrDefault(false)
    fun setUninstallBlocked(p: String, on: Boolean) = dpm.setUninstallBlocked(admin, p, on)

    /** Self-protection applied whenever we are device owner. */
    fun ensureBaseline() {
        if (releasing || !isOwner) return // never re-protect while Release all is undoing everything
        runCatching { dpm.setUninstallBlocked(admin, pkg, true) }
        Branding.apply(c) // organization name + lock screen / support messages
        runCatching { Holds.migrate(c) } // one-time: record existing manual pauses/hides (B-02)
        runCatching { Secrets.migrate(c) } // encrypt secrets stored in plain text by older versions (S-03)
        runCatching { Legacy.cleanup(c) } // undo what removed features left (Chrome rules, kiosk, hidden apps, VPN…)
        runCatching { setSelfProtected(true) } // DeviceGuard can't be force-stopped or have its data cleared
        runCatching { Updater.removeLegacyToken(c) } // public repo: no GitHub token needed
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            dpm.setPermissionGrantState(
                admin, pkg, Manifest.permission.POST_NOTIFICATIONS,
                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
            )
        }
    }

    /**
     * The enforcement service must keep running (social media block, daily limits, DNS lock), so Settings can't
     * force-stop DeviceGuard or clear its data (that would also remove the PIN). Device Owner API, Android 11+.
     */
    fun setSelfProtected(on: Boolean) {
        if (Build.VERSION.SDK_INT < 30) return
        dpm.setUserControlDisabledPackages(admin, if (on) listOf(pkg) + SiteLock.protectedApps(c) else emptyList())
    }

    /**
     * Undo every policy and give up device ownership. Slow (checks all ~400 packages), so it runs on a
     * background thread (P-01). Since 3.0 it is started from the PC only (AdbReceiver: RELEASE).
     * While it runs, [releasing] stops other features from hiding or pausing apps again.
     */
    fun releaseAll() {
        releasing = true
        try {
            Approval.disable(c)
            runCatching { SiteLock.set(c, false) } // incognito and clearing data allowed again
            runCatching { setSelfProtected(false) } // force-stop protection off while still Device Owner
            runCatching { PrivateDns.apply(c, null) }
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS) }
            RESTRICTION_GROUPS.flatMap { it.second }.forEach { r -> runCatching { dpm.clearUserRestriction(admin, r.key) } }
            runCatching { dpm.setCameraDisabled(admin, false) }
            runCatching { dpm.setScreenCaptureDisabled(admin, false) }
            Apps.packages(c).forEach { p ->
                if (isHidden(p)) runCatching { setHidden(p, false) }
                if (isSuspended(p)) runCatching { setSuspended(listOf(p), false) }
                if (isUninstallBlocked(p)) runCatching { setUninstallBlocked(p, false) }
            }
            Holds.clearAll(c) // nothing is held any more
            runCatching { dpm.setUninstallBlocked(admin, pkg, false) }
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(pkg)
            runCatching { GuardService.refresh(c) } // not Device Owner any more: the service stops
        } catch (e: Exception) {
            releasing = false // still Device Owner: features work again; send RELEASE again to retry
            throw e
        }
    }

    companion object {
        const val PLAY_STORE = "com.android.vending"

        /** True while (and after) Release all (PC: RELEASE) runs: nothing may hide or pause apps again. */
        @Volatile var releasing = false
            private set
    }
}
