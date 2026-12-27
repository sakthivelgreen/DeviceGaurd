// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.widget.LinearLayout
import android.view.Gravity
import androidx.appcompat.app.AppCompatActivity

/**
 * Site timer lock (PC-only: SITE_LOCK_ON / SITE_LOCK_OFF). Digital Wellbeing sets daily limits for sites in Chrome,
 * but anyone can raise or remove them there. While the lock is on:
 *  - Digital Wellbeing keeps running untouched (never paused, so its timers count), but its screens are closed as
 *    soon as they open ([Watcher], from usage events: no accessibility service, which payment apps refuse);
 *  - Digital Wellbeing and Chrome can't be force-stopped or have their data cleared (Mdm.setSelfProtected);
 *  - Chrome has no incognito mode, because incognito tabs aren't counted.
 */
object SiteLock {
    const val WELLBEING = "com.google.android.apps.wellbeing"
    private const val CHROME = "com.android.chrome"
    const val KEY = "siteLock"

    fun on(c: Context) = Prefs.getFlag(c, KEY)

    /** Apps whose data can't be cleared while the lock is on. */
    fun protectedApps(c: Context): List<String> = if (on(c)) listOf(WELLBEING, CHROME) else emptyList()

    /** Turns the lock on or off. Throws if Android refuses, after putting the setting back. */
    fun set(c: Context, on: Boolean) {
        val before = on(c)
        Prefs.setFlag(c, KEY, on)
        try {
            apply(c)
        } catch (e: Exception) {
            Prefs.setFlag(c, KEY, before)
            runCatching { apply(c) }
            throw e
        }
        GuardService.refresh(c)
    }

    private fun apply(c: Context) {
        val m = Mdm(c)
        m.setSelfProtected(true)
        // DeviceGuard sets no other Chrome policy, so an empty bundle is "no rules".
        m.dpm.setApplicationRestrictions(m.admin, CHROME, Bundle().apply { if (on(c)) putInt("IncognitoModeAvailability", 1) })
    }

    /** Which screens of [WELLBEING] are open, from usage events. Pure (unit-tested); reading an event twice is harmless. */
    class Screens {
        private val open = HashSet<String>()
        val visible get() = open.isNotEmpty()

        fun add(type: Int, pkg: String?, cls: String?) {
            if (pkg != WELLBEING) return
            when (type) {
                UsageEvents.Event.ACTIVITY_RESUMED -> open += cls ?: ""
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> open -= cls ?: ""
            }
        }
    }

    /** Closes Digital Wellbeing's screens. Checks only while the lock and the display are on. */
    class Watcher(private val c: Context) {
        private val thread = HandlerThread("sitelock").apply { start() }
        private val handler = Handler(thread.looper)
        private val power = c.getSystemService(PowerManager::class.java)
        private val usage = c.getSystemService(UsageStatsManager::class.java)
        private val screens = Screens()
        private var readUntil = 0L

        private val tick = object : Runnable {
            override fun run() {
                if (!on(c) || !power.isInteractive) return // [wake] starts it again
                runCatching { check() }
                handler.postDelayed(this, EVERY_MS)
            }
        }

        /** Starts checking (or checks now). Called on screen on, every minute and when the setting changes. */
        fun wake() {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }

        fun quit() { thread.quitSafely() }

        private fun check() {
            val now = System.currentTimeMillis()
            // Read the last seconds again: Android can record an event a moment late.
            val from = if (readUntil > now) now - LOOKBACK_MS else maxOf(readUntil - OVERLAP_MS, now - LOOKBACK_MS)
            val events = usage.queryEvents(from, now) ?: return
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) { events.getNextEvent(e); screens.add(e.eventType, e.packageName, e.className) }
            readUntil = now
            if (screens.visible) close()
        }

        /** Home first, then the notice on top of it: leaving the notice can't lead back to Digital Wellbeing. */
        private fun close() {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val notice = Intent(c, SiteLockedActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            c.startActivity(home)
            c.startActivity(notice)
        }
    }

    private const val EVERY_MS = 700L
    private const val OVERLAP_MS = 3_000L
    private const val LOOKBACK_MS = 10 * 60_000L
}

/** Shown when Digital Wellbeing was opened while the site timers are locked. No PIN: there is nothing to change here. */
class SiteLockedActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = (32 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            text("🔒 Site timers are locked", 22f, bold = true)
            text("Your administrator locked Digital Wellbeing. The timers keep counting; they can only be changed from the PC.", 15f)
            addView(context.materialButton("OK") { finish() })
        })
    }
}
