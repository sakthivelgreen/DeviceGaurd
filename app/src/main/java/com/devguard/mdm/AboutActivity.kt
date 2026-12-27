// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

/** App info and author. */
class AboutActivity : BaseActivity() {

    override fun onResume() {
        super.onResume()
        if (!isFinishing) render()
    }

    private fun render() {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        scrollPage("About", back = true) {
            statusCard(
                ok = true,
                headline = getString(R.string.app_name),
                detail = "Version $version · by ${getString(R.string.author)}",
                pills = listOf("Device Owner MDM", "No server", "PIN protected"),
            )
            card("App info") {
                text("Author: ${getString(R.string.author)}", 15f, bold = true)
                text("Package: $packageName", 13f).alpha = 0.7f
                text("Version: $version", 13f).alpha = 0.7f
            }
            card("What it does") {
                text(
                    "• Social media block: social apps on the blocked list can't be installed or opened (PC-locked)\n" +
                        "• Daily app limits: set here, removed or raised only from the PC (PC-locked)\n" +
                        "• Website filter: Private DNS, locked on (switch between family filters; off or any other: PC only)\n" +
                        "• Screen time: daily limits, schedules, usage\n" +
                        "• Play Store control, approved-apps mode, hide / suspend / remove any app\n" +
                        "• Bloatware cleanup with Safe / Caution / Keep ratings\n" +
                        "• 20+ device restrictions (factory reset, safe mode, USB, Wi-Fi…)\n" +
                        "• Protected by a PIN; the locked policies change only over ADB",
                    14f,
                )
            }
        }
    }
}
