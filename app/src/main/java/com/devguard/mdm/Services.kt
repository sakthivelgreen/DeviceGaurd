// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.app.Service
import android.app.admin.DeviceAdminService
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.util.concurrent.Executors

/**
 * Foreground service that enforces the policies: social media block, blocked apps, Tor block and approved-apps mode (new installs),
 * screen time (every minute), the Private DNS lock and its Wi-Fi fallback, automatic date & time, daily update check.
 */
class GuardService : Service() {
    companion object {
        /** Is the service alive in this process? */
        @Volatile var running = false
            private set

        fun needed(c: Context) = SocialBlock.active(c) || AppBlock.active(c) || Prefs.approvalMode(c) || ScreenTime.needed(c) || SiteLock.on(c) || PcLink.on(c) ||
            Prefs.privateDnsHost(c) != null || SmartDns.fallbackActive(c) || Prefs.getFlag(c, Prefs.UPD_AUTO)
        fun start(c: Context) { c.startForegroundService(Intent(c, GuardService::class.java)) }
        /** Start or stop the watcher depending on current settings. */
        fun refresh(c: Context) {
            val on = needed(c) && Mdm(c).isOwner
            runCatching { GuardJob.set(c, on) }
            if (on) runCatching { start(c) }
            else c.stopService(Intent(c, GuardService::class.java))
        }
    }

    private val siteLock by lazy { SiteLock.Watcher(applicationContext) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val pkg = i.data?.schemeSpecificPart ?: return
            if (i.action == Intent.ACTION_PACKAGE_CHANGED) return
            if (Mdm.releasing) return // Release all is unhiding apps: don't pause or uninstall them
            val replacing = i.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            // Uninstalling / pausing are system calls: off the main thread.
            work.execute {
                if (runCatching { AppBlock.onInstalled(c, pkg, replacing) }.getOrDefault(false)) return@execute
                if (runCatching { SocialBlock.onInstalled(c, pkg, replacing) }.getOrDefault(false)) return@execute
                if (!replacing) runCatching { Approval.onInstalled(c, pkg) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val n = Notify.build(this, Channel.GUARD, "DeviceGuard MDM is active", "Enforcing device policies", ongoing = true)
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        running = true
        val f = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package") }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, RECEIVER_EXPORTED) else registerReceiver(receiver, f)
        Thread { runCatching { PcLink.sync(applicationContext) } }.start() // creates its key the first time: off the main thread
        runCatching { Holds.migrate(this) } // before screen time / approval act on pauses (B-02)
        work.execute { // a crash here used to kill the whole service (uncaught in a raw Thread)
            runCatching { SocialBlock.sweep(this) }
            runCatching { AppBlock.sweep(this) }
            runCatching { Approval.sweep(this) }
            runCatching { ScreenTime.evaluate(this) }
        }

        // Private DNS lock: revert any edit (vivo Settings ignores the "Lock Private DNS" restriction).
        for (key in listOf("private_dns_mode", "private_dns_specifier")) {
            contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(key), false, dnsObserver)
        }
        // Automatic date & time lock while screen time is in use (B-05): switched back on the moment it's turned off.
        for (key in listOf(android.provider.Settings.Global.AUTO_TIME, android.provider.Settings.Global.AUTO_TIME_ZONE)) {
            contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(key), false, timeObserver)
        }
        // First start of 3.0: the filter is the Private DNS stored on the phone (network check, so on netExec).
        netExec.execute {
            runCatching { PrivateDns.ensureDefault(this) }
            runCatching { if (PrivateDns.enforce(this)) notifyDnsLocked() }
        }

        // Smart DNS: check every network the moment it connects or changes.
        runCatching { connectivity.registerDefaultNetworkCallback(netCallback) }
        runCatching { registerReceiver(wifiReceiver, IntentFilter(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)) }

        // Screen time every minute while awake, on screen on and on clock changes.
        val sf = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_DATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, sf, RECEIVER_EXPORTED) else registerReceiver(screenReceiver, sf)
    }

    /** Separate worker for installs, screen time and updates (netExec is busy with network checks). */
    private val work = Executors.newSingleThreadExecutor()

    // ---- Filter health check (SmartDns.checkNow) ----
    private val DNS_CHECK_MS = 3 * 60_000L
    @Volatile private var lastDnsCheck = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            siteLock.wake()
            // Every minute / screen on / clock change: screen time, plus a daily update check.
            work.execute {
                runCatching { ScreenTime.evaluate(c) }
                if (i.action == Intent.ACTION_SCREEN_ON) runCatching { Updater.autoCheck(c) }
            }
            // Private DNS lock without the WRITE_SECURE_SETTINGS grant: a refused put-back is retried here.
            netExec.execute { runCatching { if (PrivateDns.enforce(c)) notifyDnsLocked() } }
            // Reconnect check while a Wi-Fi network has the filter on Automatic (every 3 minutes and on screen on).
            val now = android.os.SystemClock.elapsedRealtime()
            if (SmartDns.enabled(c) && SmartDns.fallbackActive(c) && SmartDns.onWifi(c) &&
                (i.action == Intent.ACTION_SCREEN_ON || now - lastDnsCheck >= DNS_CHECK_MS)
            ) {
                lastDnsCheck = now
                netExec.execute { runCatching { SmartDns.checkNow(c) } }
            }
        }
    }

    // ---- Smart DNS network watcher ----
    private val connectivity by lazy { getSystemService(android.net.ConnectivityManager::class.java) }
    private val netExec = Executors.newSingleThreadExecutor()
    private val netHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingCheck: Runnable? = null

    private fun scheduleCheck(n: android.net.Network, delayMs: Long, force: Boolean = false) {
        pendingCheck?.let { netHandler.removeCallbacks(it) }
        val r = Runnable {
            netExec.execute {
                runCatching { SmartDns.check(this, n, force) }
                runCatching { if (PrivateDns.enforce(this)) notifyDnsLocked() } // a put-back refused while offline
            }
        }
        pendingCheck = r
        netHandler.postDelayed(r, delayMs)
    }

    /** Wi-Fi turned off: enforce the filter at once (don't wait for the next network to settle). */
    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val state = i.getIntExtra(android.net.wifi.WifiManager.EXTRA_WIFI_STATE, -1)
            if (state == android.net.wifi.WifiManager.WIFI_STATE_DISABLED || state == android.net.wifi.WifiManager.WIFI_STATE_DISABLING)
                netExec.execute { runCatching { SmartDns.enforce(c) } }
        }
    }

    private val netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) = scheduleCheck(network, 300)
        // Default network gone (e.g. Wi-Fi disconnected with no mobile data): enforce the filter right away.
        override fun onLost(network: android.net.Network) { netExec.execute { runCatching { SmartDns.enforce(this@GuardService) } } }
        override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) = scheduleCheck(network, 800)
        override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
            // With a strict Private DNS filter, Android drops VALIDATED when the filter can't be reached:
            // check right away (no 60 s de-dupe) so the phone switches to Automatic within seconds.
            val lost = !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                !SmartDns.fallbackActive(this@GuardService)
            scheduleCheck(network, if (lost) 3000 else 800, force = lost)
        }
    }

    private val dnsObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            // Off the main thread: without the ADB grant the put-back uses the Device Owner method, which checks the network.
            netExec.execute { runCatching { if (PrivateDns.enforce(this@GuardService)) notifyDnsLocked() } }
        }
    }

    private val timeObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            work.execute {
                if (runCatching { Device.enforceAutoTime(this@GuardService) }.getOrDefault(false)) {
                    Notify.post(this@GuardService, Channel.TIME_LOCK, 43, "Automatic date & time stays on",
                        "Screen time needs the correct time, so automatic date & time was switched back on.")
                }
            }
        }
    }

    private fun notifyDnsLocked() =
        Notify.post(this, Channel.DNS_LOCK, 42, "Private DNS is locked", "Your administrator set this filter. The change was undone.")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!needed(this)) { stopSelf(); return START_NOT_STICKY }
        siteLock.wake()
        netExec.execute { runCatching { PrivateDns.enforce(this) } }
        work.execute { runCatching { SocialBlock.sweep(this) }; runCatching { AppBlock.sweep(this) } } // e.g. after a change from the PC
        connectivity.activeNetwork?.let { scheduleCheck(it, 300) }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        PcLink.stop(applicationContext)
        siteLock.quit()
        runCatching { unregisterReceiver(receiver) }
        runCatching { contentResolver.unregisterContentObserver(dnsObserver) }
        runCatching { contentResolver.unregisterContentObserver(timeObserver) }
        runCatching { connectivity.unregisterNetworkCallback(netCallback) }
        runCatching { unregisterReceiver(wifiReceiver) }
        runCatching { unregisterReceiver(screenReceiver) }
        pendingCheck?.let { netHandler.removeCallbacks(it) }
        netExec.shutdownNow()
        work.shutdownNow()
        super.onDestroy()
    }
}

/**
 * Android keeps a connection to this service for as long as the app is Device Owner, and starts the app again if it
 * was killed (e.g. low memory). START_STICKY alone isn't enough: vivo doesn't restart GuardService after such a kill.
 */
class OwnerService : DeviceAdminService() {
    override fun onCreate() {
        super.onCreate()
        if (!GuardService.running) GuardService.refresh(applicationContext)
    }
}

/** Backup for [OwnerService]: every 15 minutes, starts GuardService if it isn't running. */
class GuardJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (!GuardService.running) GuardService.refresh(applicationContext)
        return false
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 1
        private const val EVERY_MS = 15 * 60_000L

        fun set(c: Context, on: Boolean) {
            val js = c.getSystemService(JobScheduler::class.java)
            if (!on) js.cancel(ID)
            else if (js.getPendingJob(ID) == null) js.schedule(
                JobInfo.Builder(ID, ComponentName(c, GuardJob::class.java)).setPeriodic(EVERY_MS).setPersisted(true).build(),
            )
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Mdm(c).ensureBaseline()
        GuardService.refresh(c)
    }
}
