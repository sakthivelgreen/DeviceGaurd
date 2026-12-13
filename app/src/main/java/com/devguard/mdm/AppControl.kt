// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Helpers shared by screen time, the social media block and the Apps screen: which apps must never be paused,
 * and silent uninstall. (Force stop and "no background running" were removed in 3.0.)
 */
object AppControl {
    /** Apps that must never be paused by screen time (would break the phone or DeviceGuard). Returns a reason, or null. */
    fun protectedReason(c: Context, pkg: String): String? {
        if (pkg == c.packageName) return "DeviceGuard can't pause itself"
        if (Bloat.classify(c, pkg).cat == BloatCat.KEEP) return "This is a core system app"
        val pm = c.packageManager
        val launcher = runCatching {
            pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        }.getOrNull()
        if (pkg == launcher) return "This is the home screen app"
        val ime = runCatching {
            android.provider.Settings.Secure.getString(c.contentResolver, "default_input_method")?.substringBefore('/')
        }.getOrNull()
        if (pkg == ime) return "This is the keyboard"
        if (pkg == runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(c) }.getOrNull()) return "This is the SMS app (OTPs)"
        if (pkg == runCatching { c.getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage }.getOrNull())
            return "This is the phone app"
        return null
    }

    /** Silent uninstall (Device Owner). Failures show a notification (InstallResultReceiver). */
    fun uninstall(c: Context, pkg: String) {
        val m = Mdm(c)
        runCatching { if (m.isUninstallBlocked(pkg)) m.setUninstallBlocked(pkg, false) }
        c.packageManager.packageInstaller.uninstall(
            pkg, InstallResultReceiver.pendingIntent(c, InstallResultReceiver.UNINSTALL, pkg).intentSender,
        )
    }
}
