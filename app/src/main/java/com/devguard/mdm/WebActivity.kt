// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

/**
 * Websites: the Private DNS filter only (3.0 removed the site list, keyword blocker and Chrome rules).
 * Read-only: the filter is set and changed from the PC (AdbReceiver: DNS_SET / DNS_OFF / DNS_FALLBACK_*),
 * and any change made on the phone is put back by GuardService.
 */
class WebActivity : BaseActivity() {

    override fun onResume() {
        super.onResume()
        if (!isFinishing) render()
    }

    private fun render() {
        val owner = Mdm(this).isOwner
        val want = Prefs.privateDnsHost(this)
        val now = PrivateDns.currentHost(this)
        val backup = SmartDns.fallbackActive(this)
        val canWrite = PrivateDns.canWrite(this)
        scrollPage("Websites", back = true, subtitle = "Private DNS filter") {
            if (!owner) card { text("⚠️ Device Owner required", 14f, bold = true, color = Palette.ORANGE) }
            statusCard(
                ok = want != null && !backup,
                headline = when {
                    want == null -> "Private DNS filter is off"
                    backup -> "Filter paused on this Wi-Fi"
                    else -> "Private DNS filter on"
                },
                detail = "🔒 Locked: can only be changed from the PC (ADB)",
                pills = listOfNotNull(want?.let { PrivateDns.providerName(it) ?: it }, if (canWrite) "Instant put-back" else null),
            )

            card("Private DNS") {
                text("Forces the phone's Private DNS (DNS-over-TLS) to a filtering service and locks it. Works in every app and browser.", 13f).alpha = 0.8f
                text("Set from the PC: " + (want?.let { h -> PrivateDns.providerName(h)?.let { "$it ($h)" } ?: h } ?: "Off"), 15f, bold = true)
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

            if (!canWrite) card("One-time setup (PC)") {
                text(
                    "Lets DeviceGuard put Private DNS back instantly (vivo Settings ignores Android's lock)" +
                        (if (PrivateDns.hasOtherUsers(context)) " and set it while Private Space exists" else "") + ".",
                    13f, color = Palette.ORANGE,
                )
                commandRow("Run once:", PrivateDns.ADB_GRANT)
            }

            card("Change from the PC (ADB)") {
                text("USB debugging on, phone connected. Tap a command to copy it.", 12f).alpha = 0.7f
                commandRow("Set (or change) the filter:", AdbReceiver.command(AdbReceiver.DNS_SET, "--es host family.adguard-dns.com"))
                commandRow("Turn the filter off:", AdbReceiver.command(AdbReceiver.DNS_OFF))
                commandRow("Wi-Fi fallback off (filter on every network):", AdbReceiver.command(AdbReceiver.DNS_FALLBACK_OFF))
                commandRow("Wi-Fi fallback on:", AdbReceiver.command(AdbReceiver.DNS_FALLBACK_ON))
                text("Filters: " + PrivateDns.PROVIDERS.filter { it.host != null }.joinToString(" · ") { "${it.name}: ${it.host}" }, 12f).alpha = 0.7f
            }

            text("Tip: browsers cache lookups. If a blocked site still opens, close and reopen the browser.", 12f).alpha = 0.6f
        }
    }
}
