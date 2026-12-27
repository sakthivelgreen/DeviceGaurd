// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Screen time: daily app limits, schedules (apps by time), temporary unlock and usage data.
 *
 * [evaluate] runs every minute from GuardService (TIME_TICK) and on screen on. It works out which apps
 * should be paused right now (limit reached or inside a schedule, minus temporary unlocks) and suspends /
 * un-suspends only the apps it manages (Prefs.stSuspended).
 *
 * PC-locked daily limits (3.1): a limit is set in the app, and from then on the app can only make it stricter.
 * Removing a limit, raising it or giving extra time to a limited app is PC-only (AdbReceiver: LIMIT_SET,
 * LIMIT_REMOVE, LIMIT_EXTRA). Without usage access the time can't be measured, so apps with a limit stay
 * paused until access is given back (fail closed). The 3.0 Snapchat lock was removed in 3.1.
 */
object ScreenTime {
    data class Schedule(
        val id: String,
        val name: String,
        val days: Int,          // bit 0 = Monday … bit 6 = Sunday
        val start: Int,         // minutes after midnight
        val end: Int,           // minutes after midnight (end < start = overnight)
        val apps: Set<String>,
        val enabled: Boolean,
    ) {
        fun toJson() = JSONObject().put("id", id).put("name", name).put("days", days).put("start", start).put("end", end)
            .put("apps", JSONArray(apps.toList())).put("enabled", enabled)

        companion object {
            // Schedules saved by 2.x also have "sites" (Chrome rules, removed in 3.0): ignored.
            fun from(o: JSONObject) = Schedule(
                o.getString("id"), o.optString("name", "Schedule"), o.optInt("days", 127),
                o.optInt("start", 0), o.optInt("end", 0),
                o.optJSONArray("apps").toSet(), o.optBoolean("enabled", true),
            )
        }
    }

    private fun JSONArray?.toSet(): Set<String> = if (this == null) emptySet() else (0 until length()).map { getString(it) }.toSet()

    // ---------- PC-locked limits ----------
    const val MAX_MIN = 1440

    /**
     * May the app (not the PC) change a limit from [current] to [new] minutes? Pure (unit-tested). Adding a limit
     * or making one stricter is fine; removing it (null) or raising it is PC-only.
     */
    fun appMayChange(current: Int?, new: Int?): Boolean = when {
        new == null -> current == null
        current == null -> true
        else -> new <= current
    }

    fun hasLimit(c: Context, pkg: String) = pkg in limits(c)

    // ---------- storage ----------
    /** The daily limits: package → minutes a day. */
    fun limits(c: Context): Map<String, Int> {
        val o = runCatching { JSONObject(Prefs.getStr(c, Prefs.ST_LIMITS) ?: "{}") }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { o.getInt(it) }
    }

    /**
     * Sets (or with null removes) [pkg]'s limit. From the app ([fromPc] false) only a new or stricter limit is
     * accepted (see [appMayChange]); returns false if refused. B-08: same lock as evaluate(), so JSON
     * read-modify-writes can't overwrite each other.
     */
    @Synchronized
    fun setLimit(c: Context, pkg: String, minutes: Int?, fromPc: Boolean = false): Boolean {
        val all = limits(c).toMutableMap()
        if (!fromPc && !appMayChange(all[pkg], minutes)) return false
        val old = all[pkg]
        if (minutes == null) all.remove(pkg) else all[pkg] = minutes.coerceIn(1, MAX_MIN)
        Prefs.setStr(c, Prefs.ST_LIMITS, JSONObject(all as Map<*, *>).toString())
        if (!fromPc) clearTempAllow(c, pkg) // extra time given before the limit can't outlast it
        // Today's extra time stays when the PC raises the limit; a lower limit counts at once.
        if (!fromPc || minutes == null || (old != null && minutes < old)) clearExtra(c, pkg)
        GuardService.refresh(c)
        return true
    }

    fun schedules(c: Context): List<Schedule> {
        val a = runCatching { JSONArray(Prefs.getStr(c, Prefs.ST_SCHEDULES) ?: "[]") }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { runCatching { Schedule.from(a.getJSONObject(it)) }.getOrNull() }
    }

    @Synchronized
    fun saveSchedule(c: Context, s: Schedule) {
        val list = schedules(c).filter { it.id != s.id } + s
        Prefs.setStr(c, Prefs.ST_SCHEDULES, JSONArray(list.map { it.toJson() }).toString())
        GuardService.refresh(c)
    }

    @Synchronized
    fun deleteSchedule(c: Context, id: String) {
        Prefs.setStr(c, Prefs.ST_SCHEDULES, JSONArray(schedules(c).filter { it.id != id }.map { it.toJson() }).toString())
    }

    private fun tempAllow(c: Context): MutableMap<String, Long> {
        val o = runCatching { JSONObject(Prefs.getStr(c, Prefs.ST_TEMP_ALLOW) ?: "{}") }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
    }

    /**
     * Lets [pkg] run for [minutes] even if a limit or schedule blocks it. From the app only for apps without a
     * daily limit (extra time for a limited app is PC-only); returns false if refused.
     */
    @Synchronized
    fun allowFor(c: Context, pkg: String, minutes: Int, fromPc: Boolean = false): Boolean {
        if (!fromPc && hasLimit(c, pkg)) return false
        val m = tempAllow(c).apply { put(pkg, System.currentTimeMillis() + minutes * 60_000L) }
        Prefs.setStr(c, Prefs.ST_TEMP_ALLOW, JSONObject(m as Map<*, *>).toString())
        evaluate(c)
        return true
    }

    @Synchronized
    fun clearTempAllow(c: Context, pkg: String) {
        val m = tempAllow(c)
        if (m.remove(pkg) != null) Prefs.setStr(c, Prefs.ST_TEMP_ALLOW, JSONObject(m as Map<*, *>).toString())
    }

    // ---------- extra time today (PC only) ----------
    /** Today's raised limits: package → minutes. Empty on a new day. */
    private fun extraToday(c: Context): Map<String, Int> {
        val o = runCatching { JSONObject(Prefs.getStr(c, Prefs.ST_EXTRA) ?: "{}") }.getOrDefault(JSONObject())
        if (o.optLong("day") != startOfDay()) return emptyMap()
        val apps = o.optJSONObject("apps") ?: return emptyMap()
        return apps.keys().asSequence().associateWith { apps.getInt(it) }
    }

    private fun saveExtra(c: Context, m: Map<String, Int>) =
        Prefs.setStr(c, Prefs.ST_EXTRA, JSONObject().put("day", startOfDay()).put("apps", JSONObject(m)).toString())

    private fun clearExtra(c: Context, pkg: String) {
        val m = extraToday(c)
        if (pkg in m) saveExtra(c, m - pkg)
    }

    /** Today's limit for [pkg]: its daily limit [min], or more if the PC gave extra time today. */
    fun limitToday(c: Context, pkg: String, min: Int): Int = maxOf(min, extraToday(c)[pkg] ?: 0)

    /**
     * Today's limit after [add] extra minutes, counted as time in the app, not on the clock. It's added to the
     * limit (or to earlier extra time), or to the time already used if that is more. Pure (unit-tested).
     */
    fun withExtra(limitToday: Int, usedMs: Long, add: Int): Int = maxOf(limitToday, ((usedMs + 59_999) / 60_000).toInt()) + add

    /**
     * Gives [pkg] [add] more minutes today and returns today's new limit. Without a daily limit it's clock time
     * ([allowFor]) and returns null. Inside a schedule, or without usage access, it's allowed by the clock as well.
     */
    @Synchronized
    fun addExtra(c: Context, pkg: String, add: Int): Int? {
        val min = limits(c)[pkg]
        if (min == null) { allowFor(c, pkg, add, fromPc = true); return null }
        val total = withExtra(limitToday(c, pkg, min), usageToday(c)[pkg] ?: 0L, add)
        saveExtra(c, extraToday(c) + (pkg to total))
        if (!hasUsageAccess(c) || schedules(c).any { isActive(it) && pkg in it.apps }) allowFor(c, pkg, add, fromPc = true)
        else evaluate(c)
        return total
    }

    fun allowedUntil(c: Context, pkg: String): Long = tempAllow(c)[pkg]?.takeIf { it > System.currentTimeMillis() } ?: 0L

    fun needed(c: Context) = limits(c).isNotEmpty() || schedules(c).any { it.enabled } ||
        Prefs.stSuspended(c).isNotEmpty()

    // ---------- usage access ----------
    fun hasUsageAccess(c: Context): Boolean = runCatching {
        val ops = c.getSystemService(AppOpsManager::class.java)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), c.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    const val ADB_USAGE = "adb shell appops set ${BuildConfig.APPLICATION_ID} GET_USAGE_STATS allow"

    private fun startOfDay(daysAgo: Int = 0): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, -daysAgo)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Foreground time per app since midnight (ms), from usage events. Incremental: see [today]. */
    fun usageToday(c: Context): Map<String, Long> =
        if (!hasUsageAccess(c)) emptyMap() else today.get(c, startOfDay(), System.currentTimeMillis())

    /** Foreground time per app for one past day (0 = today). */
    fun usageForDay(c: Context, daysAgo: Int): Map<String, Long> {
        if (daysAgo == 0) return usageToday(c)
        return usageBetween(c, startOfDay(daysAgo), startOfDay(daysAgo - 1))
    }

    private const val LOOKBACK_MS = 12 * 3600_000L
    private const val FULL_READ_MS = 10 * 60_000L
    private const val LATE_STOP_MS = 10_000L

    private fun usageBetween(c: Context, start: Long, end: Long): Map<String, Long> {
        if (!hasUsageAccess(c)) return emptyMap()
        // B-09: start reading 12 h early, so an app already on screen at [start] (e.g. open at midnight) is seen;
        // only the part inside [start, end] is counted.
        val tally = Tally(start)
        readEvents(c, start - LOOKBACK_MS, end, tally)
        return tally.until(end)
    }

    /** Feeds the usage events [from, to) to [tally], which carries over between calls. */
    private fun readEvents(c: Context, from: Long, to: Long, tally: Tally) {
        if (to <= from) return
        val events = c.getSystemService(UsageStatsManager::class.java).queryEvents(from, to)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            tally.add(e.eventType, e.packageName, e.className, e.timeStamp)
        }
    }

    /**
     * Foreground time per app after [start]. Pure (no Android calls), so it can be unit-tested.
     *
     * Tracks each screen (activity) of an app, not just the app: moving from screen A to B is logged as
     * "A paused, B resumed, A stopped", and that late stop of A must not end the time of B.
     */
    internal class Tally(private val start: Long) {
        private val total = HashMap<String, Long>()
        private val since = HashMap<String, Long>()                       // app → on screen since
        private val screens = HashMap<String, HashMap<String, Long>>()    // app → its open screens → resumed at
        private val pausedAt = HashMap<Pair<String, String>, Long>()      // screen → last pause

        fun add(type: Int, pkg: String?, cls: String?, time: Long) {
            if (type == UsageEvents.Event.SCREEN_NON_INTERACTIVE) { // screen off: nothing is in use
                since.keys.toList().forEach { close(it, time) }
                return
            }
            if (pkg == null) return
            val screen = cls ?: ""
            when (type) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    screens.getOrPut(pkg) { HashMap() }[screen] = time
                    since.putIfAbsent(pkg, time)
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> { pausedAt[pkg to screen] = time; leave(pkg, screen, time) }
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    // The same screen opened again on top of itself: this is the late stop of the old copy.
                    val resumed = screens[pkg]?.get(screen) ?: return
                    val reopened = pausedAt[pkg to screen]?.let { resumed - it < LATE_STOP_MS } == true
                    if (!(reopened && time - resumed < LATE_STOP_MS)) leave(pkg, screen, time)
                }
            }
        }

        private fun leave(pkg: String, screen: String, time: Long) {
            val open = screens[pkg] ?: return
            if (open.remove(screen) != null && open.isEmpty()) close(pkg, time)
        }

        private fun close(pkg: String, time: Long) {
            screens.remove(pkg)
            val d = time - maxOf(since.remove(pkg) ?: return, start)
            if (d > 0) total[pkg] = (total[pkg] ?: 0L) + d
        }

        /** The total, plus the time apps still on screen have been open until [now]. */
        fun until(now: Long): Map<String, Long> {
            val r = HashMap(total)
            since.forEach { (p, t) -> val d = now - maxOf(t, start); if (d > 0) r[p] = (r[p] ?: 0L) + d }
            return r
        }
    }

    /**
     * Today's usage, read incrementally (A-03): the screen-time check runs every minute, and each call now reads
     * only the events since the previous call instead of everything since midnight (plus the 12 h look-back).
     * Starts again on a new day, if the clock went back, and every 10 minutes (so an event Android recorded a
     * moment late can't skew the total for the rest of the day).
     */
    private val today = object {
        private var dayStart = 0L
        private var readUntil = 0L
        private var fullAt = 0L
        private var tally = Tally(0L)

        @Synchronized
        fun get(c: Context, start: Long, now: Long): Map<String, Long> {
            if (start != dayStart || now < readUntil || now - fullAt > FULL_READ_MS) {
                dayStart = start; readUntil = start - LOOKBACK_MS; fullAt = now; tally = Tally(start)
            }
            readEvents(c, readUntil, now, tally)
            readUntil = now
            return tally.until(now)
        }
    }

    // ---------- schedule time maths ----------
    private fun dayBit(cal: Calendar): Int = 1 shl ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) // Mon=0 … Sun=6

    fun isActive(s: Schedule, now: Calendar = Calendar.getInstance()): Boolean {
        if (!s.enabled || s.days == 0 || s.start == s.end) return false
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val today = dayBit(now)
        val yesterday = dayBit((now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) })
        return if (s.start < s.end) (s.days and today) != 0 && minute >= s.start && minute < s.end
        else ((s.days and today) != 0 && minute >= s.start) || ((s.days and yesterday) != 0 && minute < s.end)
    }

    // ---------- engine ----------
    @Synchronized
    fun evaluate(c: Context) {
        val m = Mdm(c)
        if (!m.isOwner) return
        runCatching { Device.enforceAutoTime(c) } // B-05: limits count by the clock, so keep network time on
        val now = System.currentTimeMillis()

        // Prune expired temporary unlocks.
        val temp = tempAllow(c)
        if (temp.values.any { it <= now }) {
            temp.entries.removeAll { it.value <= now }
            Prefs.setStr(c, Prefs.ST_TEMP_ALLOW, JSONObject(temp as Map<*, *>).toString())
        }

        val reasons = HashMap<String, String>()
        val limits = limits(c)
        if (limits.isNotEmpty()) {
            if (hasUsageAccess(c)) {
                val usage = usageToday(c)
                limits.forEach { (pkg, min) ->
                    val today = limitToday(c, pkg, min) // with the extra time the PC gave today
                    if ((usage[pkg] ?: 0L) >= today * 60_000L) reasons[pkg] = "today's limit ($today min) reached"
                }
            } else {
                // Fail closed: without usage access the locked limits can't be counted.
                limits.forEach { (pkg, min) -> reasons[pkg] = "usage access is off, so its $min-minute limit can't be counted" }
            }
        }
        val active = schedules(c).filter { isActive(it) }
        active.forEach { s -> s.apps.forEach { reasons.putIfAbsent(it, "\"${s.name}\" schedule") } }
        temp.keys.forEach { reasons.remove(it) } // extra time (for a limited app only the PC gives it)
        reasons.keys.removeAll { AppControl.protectedReason(c, it) != null }

        val desired = reasons.keys
        val current = Prefs.stSuspended(c)
        val toSuspend = desired - current
        val toRelease = current - desired
        // Holds: releasing only drops Screen time's claim. Apps also paused by you or by approval stay paused.
        val failed = Holds.set(c, Hold.SUSPEND_SCREEN_TIME, toSuspend, true)
        Holds.set(c, Hold.SUSPEND_SCREEN_TIME, toRelease, false)
        (toSuspend - failed.toSet()).forEach { notify(c, it, reasons[it] ?: "screen time") }
    }

    private fun notify(c: Context, pkg: String, why: String) =
        Notify.post(c, Channel.SCREEN_TIME, ("st$pkg").hashCode(), "${Apps.label(c, pkg)} is paused", "Screen time: $why.")

    fun fmt(ms: Long): String {
        val min = ms / 60_000
        return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
    }

    fun fmtTime(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

    /** A time of day (24 h) for [ms], e.g. "17:45". */
    fun clock(ms: Long): String = Calendar.getInstance().apply { timeInMillis = ms }
        .let { fmtTime(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)) }
}
