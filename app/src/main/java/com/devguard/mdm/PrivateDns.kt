// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock

/**
 * The website filter: the phone's Private DNS (DNS-over-TLS) forced to a filtering resolver and locked.
 * Covers every app and browser. In the app it can only be switched between the family filters ([switchTo]);
 * another host, or no filter, is PC-only (AdbReceiver: DNS_SET / DNS_OFF). GuardService puts it back whenever
 * anything else changes it.
 *
 * On the first start of 3.0 the filter is taken from the phone itself: the Private DNS host already stored in
 * Android's settings ([ensureDefault]); AdGuard Family if none is stored.
 */
object PrivateDns {
    /** [onPhone]: the app may switch to it. Only filters that block adult content; the rest are PC-only. */
    data class Provider(val name: String, val host: String?, val desc: String, val onPhone: Boolean = false)

    /** Used when the phone has no Private DNS host stored yet. */
    const val DEFAULT_HOST = "family.adguard-dns.com"

    const val UNAFFILIATED_HELP =
        "Android won't let DeviceGuard use its normal method because Private Space (or App Clone / Guest) can't be managed by DeviceGuard. " +
            "Run the one-time permission command on the PC, then set the DNS again:\n" +
            "adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS"

    /** One-time ADB grant that lets the app write and lock Private DNS itself. */
    const val ADB_GRANT = "adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS"

    /** Prefs key: the last built-in filter host used (restored when a removed NextDNS host is migrated). */
    const val LAST_FAMILY = "lastFamilyDns"

    /** Prefs key: the filter was taken from the phone's stored Private DNS once (3.0 first start). */
    const val SEEDED = "dnsSeeded"

    private const val MODE = "private_dns_mode"
    private const val SPEC = "private_dns_specifier"

    /** True after the one-time ADB grant: the app can write Private DNS directly and auto-revert edits. */
    fun canWrite(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Turns input like "https://Dns.Example.com/" into "dns.example.com", or null if it isn't a host name. */
    fun normalizeHost(input: String): String? {
        var d = input.trim().lowercase()
        d = d.removePrefix("tls://").removePrefix("https://").removePrefix("http://")
        d = d.substringBefore('/').substringBefore(':').trimEnd('.')
        return if (Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$").matches(d)) d else null
    }

    /** The Private DNS host stored in Android's settings (even while Private DNS is off), or null. */
    fun storedHost(c: Context): String? = runCatching {
        android.provider.Settings.Global.getString(c.contentResolver, SPEC)?.let { normalizeHost(it) }
    }.getOrNull()

    /**
     * 3.0 first start (blocking: network check; call off the main thread): the filter becomes the Private DNS host
     * stored on the phone ([storedHost]), or [DEFAULT_HOST]. Only once: after that only the PC changes it, so a
     * "DNS_OFF" from the PC stays off. A phone that already had a filter chosen keeps it.
     */
    fun ensureDefault(c: Context) {
        if (Prefs.getFlag(c, SEEDED) || !Mdm(c).isOwner) return
        Prefs.setFlag(c, SEEDED, true)
        if (Prefs.privateDnsHost(c) != null) return
        val host = storedHost(c) ?: DEFAULT_HOST
        val msg = apply(c, host)
        // No internet right now (or Android's check failed): keep the choice; enforce() sets it once the phone is online.
        if (Prefs.privateDnsHost(c) == null) {
            Prefs.setPrivateDnsHost(c, host)
            runCatching { Mdm(c).setRestriction(android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS, true) }
            android.util.Log.i("DeviceGuard", "Private DNS default saved, not applied yet: $msg")
        }
    }

    /**
     * Writes Private DNS directly. The "Lock Private DNS" restriction makes SettingsProvider silently
     * ignore writes from every app (only the system Settings app is exempt, which is how vivo Settings
     * can still change it), so the restriction is lifted for a moment and restored right after.
     * Returns true only if the new value was actually stored.
     */
    internal fun write(c: Context, host: String?): Boolean {
        val m = Mdm(c)
        val cr = c.contentResolver
        val key = android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS
        val locked = m.isOwner && m.hasRestriction(key)
        if (locked) runCatching { m.setRestriction(key, false) }
        val ok = runCatching {
            if (host == null) {
                android.provider.Settings.Global.putString(cr, MODE, "opportunistic")
                android.provider.Settings.Global.getString(cr, MODE) == "opportunistic"
            } else {
                android.provider.Settings.Global.putString(cr, SPEC, host)
                android.provider.Settings.Global.putString(cr, MODE, "hostname")
                android.provider.Settings.Global.getString(cr, MODE) == "hostname" &&
                    android.provider.Settings.Global.getString(cr, SPEC) == host
            }
        }.getOrDefault(false)
        if (locked) runCatching { m.setRestriction(key, true) }
        return ok
    }

    @Volatile private var lastDpmTry = 0L

    /**
     * Lock enforcement (call off the main thread: the Device Owner method checks the network): if Private DNS
     * differs from the chosen host (e.g. changed in vivo Settings, which ignores the "Lock Private DNS"
     * restriction), put it back. With the one-time WRITE_SECURE_SETTINGS grant the setting is written directly;
     * without it the Device Owner method is used (at most every 30 s). Returns true if a change was reverted.
     * Same lock as [apply]: otherwise it could see a switch half done and put the old filter back.
     */
    @Synchronized
    fun enforce(c: Context): Boolean {
        val want = Prefs.privateDnsHost(c) ?: return false
        val m = Mdm(c)
        if (!m.isOwner || Mdm.releasing) return false
        val cr = c.contentResolver
        val mode = android.provider.Settings.Global.getString(cr, MODE)
        val spec = android.provider.Settings.Global.getString(cr, SPEC)
        if (SmartDns.fallbackActive(c)) {
            // Backup mode: this network blocks the filter's DNS, so Private DNS stays on "automatic".
            if (mode == "opportunistic" || !canWrite(c)) return false
            write(c, null)
            return true
        }
        if (mode == "hostname" && spec == want) return false
        if (canWrite(c)) {
            write(c, want)
            return true
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastDpmTry < 30_000) return false
        lastDpmTry = now
        val ok = runCatching {
            m.dpm.setGlobalPrivateDnsModeSpecifiedHost(m.admin, want) == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
        }.getOrDefault(false)
        if (ok) runCatching { m.setRestriction(android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS, true) }
        return ok
    }

    /** True if users other than the main one exist (they block phone-wide policies like Private DNS). */
    fun hasOtherUsers(c: Context): Boolean = runCatching {
        c.getSystemService(android.os.UserManager::class.java).userProfiles.size > 1 ||
            Mdm(c).dpm.getSecondaryUsers(Mdm(c).admin).isNotEmpty()
    }.getOrDefault(false)

    /** Well-known filters, for readable names on the screen and in the README. Any DNS-over-TLS host works. */
    val PROVIDERS = listOf(
        Provider("Off", null, "Phone default, no filtering"),
        Provider("Cloudflare Family", "family.cloudflare-dns.com", "Blocks adult content and malware", onPhone = true),
        Provider("Cloudflare Security", "security.cloudflare-dns.com", "Blocks malware only"),
        Provider("AdGuard Family", "family.adguard-dns.com", "Blocks adult content, ads and trackers; forces SafeSearch", onPhone = true),
    )

    /** The filters the app may switch between: the family ones, never "Off", malware-only or a custom host. */
    val PHONE_CHOICES = PROVIDERS.filter { it.onPhone && it.host != null }

    /** May the app (not the PC) set [host]? Pure (unit-tested). */
    fun phoneMayChoose(host: String?) = host != null && PHONE_CHOICES.any { it.host == host }

    /**
     * Switches to another family filter from the app. Blocking (network check): call off the main thread.
     * Returns a message. On a Wi-Fi that blocks the filter (fallback active) no filter can be tested, so the choice
     * is saved and used as soon as a network allows it.
     */
    fun switchTo(c: Context, host: String): String {
        if (!phoneMayChoose(host)) return "Only the family filters can be chosen on the phone"
        if (!Mdm(c).isOwner) return "Device Owner required"
        val name = providerName(host)
        if (SmartDns.fallbackActive(c)) {
            Prefs.setPrivateDnsHost(c, host)
            Prefs.setStr(c, LAST_FAMILY, host)
            SmartDns.checkNow(c)
            if (SmartDns.fallbackActive(c)) return "$name is saved. It starts when you leave this Wi-Fi, which blocks the filter."
            return "Filter switched to $name"
        }
        val msg = apply(c, host)
        return if (Prefs.privateDnsHost(c) == host) "Filter switched to $name" else msg
    }

    fun providerName(host: String?): String? = PROVIDERS.firstOrNull { it.host != null && it.host == host }?.name

    /** Current Private DNS host (as Android uses it right now), or null if Private DNS isn't on a host. */
    fun currentHost(c: Context): String? {
        val m = Mdm(c)
        if (m.isOwner) runCatching {
            if (m.dpm.getGlobalPrivateDnsMode(m.admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME)
                return m.dpm.getGlobalPrivateDnsHost(m.admin)
        }
        // Fallback: read the system setting directly (covers a host set with adb "settings put global ...").
        return runCatching {
            val cr = c.contentResolver
            if (android.provider.Settings.Global.getString(cr, MODE) == "hostname")
                android.provider.Settings.Global.getString(cr, SPEC)?.takeIf { it.isNotBlank() }
            else null
        }.getOrNull()
    }

    const val ADB_OFF = "adb shell settings put global private_dns_mode opportunistic"

    /**
     * Sets ([host]) or turns off (null) the filter. Called from the PC (AdbReceiver), on the first start and by [switchTo].
     * Blocking (network check): call off the main thread. Returns a message.
     * Uses the Device Owner API first; if Android refuses (Private Space = unaffiliated user),
     * writes the setting directly when the one-time ADB grant is present.
     * The host is remembered so GuardService can auto-revert edits (vivo Settings ignores the lock).
     */
    @Synchronized
    fun apply(c: Context, host: String?): String {
        val m = Mdm(c)
        if (!m.isOwner) return "Device Owner required"
        val wasFallback = SmartDns.fallbackActive(c)
        SmartDns.reset(c) // leave backup mode; the network check runs again for the new choice
        SmartDns.forgetNetworks(c)
        if (host == null) {
            Prefs.setPrivateDnsHost(c, null)
            val ok = runCatching { m.dpm.setGlobalPrivateDnsModeOpportunistic(m.admin); true }.getOrDefault(false) ||
                (canWrite(c) && write(c, null))
            runCatching { m.setRestriction(android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS, false) }
            GuardService.refresh(c)
            return if (ok) "Private DNS filter turned off (Private DNS is on Automatic and unlocked)."
            else "Couldn't turn it off. Run:\n$ADB_OFF"
        }

        setHost(c, m, host)?.let { error ->
            // The old filter stays. If this Wi-Fi blocks it, go back to Automatic, or the internet would stop here.
            if (wasFallback && Prefs.privateDnsHost(c) != null) SmartDns.enterFallback(c)
            return error
        }
        Prefs.setPrivateDnsHost(c, host)
        if (PROVIDERS.any { it.host == host }) Prefs.setStr(c, LAST_FAMILY, host) // the family filter used last
        runCatching { m.setRestriction(android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS, true) }
        GuardService.refresh(c)
        return if (canWrite(c)) "Private DNS filter set: $host (locked: any change on the phone is put back at once)."
        else "Private DNS filter set: $host (locked: changes on the phone are put back, usually within a minute). " +
            "For instant put-back on vivo, run the one-time command:\n$ADB_GRANT"
    }

    /** Tests [host] and stores it as Android's Private DNS. Returns null if done, or why not. */
    private fun setHost(c: Context, m: Mdm, host: String): String? {
        val viaDpm: Int? = try {
            m.dpm.setGlobalPrivateDnsModeSpecifiedHost(m.admin, host)
        } catch (e: SecurityException) {
            null // unaffiliated user (Private Space / App Clone) - try the direct method below
        }
        when (viaDpm) {
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR -> Unit
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING -> {
                // Android's check looks the name up through the CURRENT filter, which may block it.
                // Re-test by IP and write directly if it really works.
                if (!(canWrite(c) && SmartDns.dotReachable(host) && write(c, host)))
                    return "$host didn't respond as a DNS-over-TLS server. Check the name and the internet connection."
            }
            null -> {
                if (!canWrite(c)) return UNAFFILIATED_HELP
                if (!SmartDns.dotReachable(host)) return "$host didn't respond as a DNS-over-TLS server. Check the name and the internet connection."
                if (!write(c, host)) return "Couldn't write the Private DNS setting"
            }
            else -> return "Couldn't set Private DNS"
        }
        return null
    }
}
