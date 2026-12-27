// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

/**
 * Websites: the Private DNS filter and the site timer lock. Here the filter can only be switched between the
 * family ones (PrivateDns.switchTo); a custom host, turning it off, the Wi-Fi fallback and the site timer lock
 * are PC-only (AdbReceiver). Redraws while open when any of it changes (PC command, Wi-Fi fallback, put-back).
 */
class WebActivity : BaseActivity() {

    private var switching: String? = null // host being switched to
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val redraw = Runnable { if (!isFinishing && !isDestroyed) render() }
    private val prefsWatch = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in WATCHED) redrawSoon()
    }
    private val dnsWatch = object : android.database.ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = redrawSoon()
    }

    /** One redraw for several changes in a row (a switch writes three settings). */
    private fun redrawSoon() {
        handler.removeCallbacks(redraw)
        handler.postDelayed(redraw, 200)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        Prefs.watch(this, prefsWatch)
        for (key in listOf("private_dns_mode", "private_dns_specifier"))
            contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(key), false, dnsWatch)
        render()
    }

    override fun onPause() {
        Prefs.unwatch(this, prefsWatch)
        contentResolver.unregisterContentObserver(dnsWatch)
        handler.removeCallbacks(redraw)
        super.onPause()
    }

    private fun switchTo(p: PrivateDns.Provider) {
        val host = p.host ?: return
        confirm("Switch to ${p.name}?", "${p.desc}.\n\nWebsites are filtered by this service in every app and browser.", "Switch") {
            if (switching != null) return@confirm
            switching = host
            render()
            val app = applicationContext
            inBackground({ runCatching { PrivateDns.switchTo(app, host) }.getOrElse { "Couldn't switch: ${it.message ?: it.javaClass.simpleName}" } }) { msg ->
                switching = null
                toast(msg)
                render()
            }
        }
    }

    private companion object {
        val WATCHED = setOf(Prefs.K_PRIVATE_DNS_HOST, Prefs.DNS_FALLBACK, Prefs.SMART_DNS_OFF, SiteLock.KEY)
    }

    private fun render() {
        val owner = Mdm(this).isOwner
        val want = Prefs.privateDnsHost(this)
        val now = PrivateDns.currentHost(this)
        val backup = SmartDns.fallbackActive(this)
        val canWrite = PrivateDns.canWrite(this)
        scrollPage("Websites", back = true, subtitle = "Private DNS filter and site timers") {
            if (!owner) card { text("⚠️ Device Owner required", 14f, bold = true, color = Palette.ORANGE) }
            statusCard(
                ok = want != null && !backup,
                headline = when {
                    want == null -> "Private DNS filter is off"
                    backup -> "Filter paused on this Wi-Fi"
                    else -> "Private DNS filter on"
                },
                detail = "🔒 Locked on: choose a filter below. Only the PC can turn it off",
                pills = listOfNotNull(want?.let { PrivateDns.providerName(it) ?: it }, if (canWrite) "Instant put-back" else null),
            )

            card("Private DNS") {
                text("Forces the phone's Private DNS (DNS-over-TLS) to a filtering service and locks it. Works in every app and browser.", 13f).alpha = 0.8f
                text("Filter: " + (want?.let { h -> PrivateDns.providerName(h)?.let { "$it ($h)" } ?: h } ?: "Off"), 15f, bold = true)
                text(
                    "Android is using now: " + when {
                        now != null -> now
                        backup -> "Automatic (this Wi-Fi blocks the filter's DNS)"
                        else -> "Automatic / off"
                    },
                    13f,
                    color = if (want != null && now == want) Palette.GREEN else Palette.ORANGE,
                )
                if (want != null) text(
                    if (canWrite) "🔒 If anyone changes Private DNS, it's switched back at once."
                    else "🔒 If anyone changes Private DNS, it's switched back (usually within a minute). Run the one-time command below to make it instant.",
                    12f, color = Palette.GREEN,
                )
                if (want != null && SmartDns.autoOn(context)) text(
                    "On a Wi-Fi that blocks the filter's secure DNS (port 853, e.g. some office Wi-Fi), Private DNS switches to Automatic there " +
                        "so the internet keeps working, and the filter comes back when you leave it. Mobile data always uses the filter.",
                    12f,
                ).alpha = 0.7f
            }

            if (owner) card("Choose the filter") {
                text("Switch between these filters here. Another DNS, or no filter, needs the PC.", 13f).alpha = 0.8f
                PrivateDns.PHONE_CHOICES.forEach { p ->
                    val current = p.host == want
                    val label = when {
                        switching == p.host -> "Switching to ${p.name}…"
                        current -> "✓ ${p.name}"
                        else -> p.name
                    }
                    addView(context.materialButton(label, outlined = !current) { if (!current) switchTo(p) }.apply { isEnabled = switching == null })
                    text(p.desc, 12f).alpha = 0.7f
                }
            }

            if (!canWrite) card("One-time setup (PC)") {
                text(
                    "Lets DeviceGuard put Private DNS back instantly (vivo Settings ignores Android's lock)" +
                        (if (PrivateDns.hasOtherUsers(context)) " and set it while Private Space exists" else "") + ".",
                    13f, color = Palette.ORANGE,
                )
                commandRow("Run once:", PrivateDns.ADB_GRANT)
            }

            card("PC only (ADB)") {
                text("USB debugging on, phone connected. Tap a command to copy it.", 12f).alpha = 0.7f
                commandRow("Set any filter (also a custom host):", AdbReceiver.command(AdbReceiver.DNS_SET, "--es host family.adguard-dns.com"))
                commandRow("Turn the filter off:", AdbReceiver.command(AdbReceiver.DNS_OFF))
                commandRow("Wi-Fi fallback off (filter on every network):", AdbReceiver.command(AdbReceiver.DNS_FALLBACK_OFF))
                commandRow("Wi-Fi fallback on:", AdbReceiver.command(AdbReceiver.DNS_FALLBACK_ON))
            }

            card("Site timers (Digital Wellbeing)") {
                val locked = SiteLock.on(context)
                text(if (locked) "🔒 Locked" else "Not locked", 15f, bold = true, color = if (locked) Palette.GREEN else Palette.ORANGE)
                text("Set daily limits for sites in Digital Wellbeing → Dashboard → Chrome, then lock them from the PC. While locked, " +
                    "Digital Wellbeing can't be opened and Chrome has no incognito mode. Chrome only.", 13f).alpha = 0.8f
                commandRow("Lock:", AdbReceiver.command(AdbReceiver.SITE_LOCK_ON))
                commandRow("Unlock (to change a timer):", AdbReceiver.command(AdbReceiver.SITE_LOCK_OFF))
            }

            text("Tip: browsers cache lookups. If a blocked site still opens, close and reopen the browser.", 12f).alpha = 0.6f
        }
    }
}
