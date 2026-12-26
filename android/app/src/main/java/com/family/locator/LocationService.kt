package com.family.locator

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Battery-saving location sharing, shown with a permanent notification while it runs.
 *  - Every 6 hours: one Wi-Fi / mobile-tower fix (no GPS), sent to the family map.
 *  - Every minute: asks the server whether the parent tapped "Locate now";
 *    if so, takes one GPS fix (falls back to Wi-Fi/tower if GPS can't get one) and sends it.
 * GPS is never left running.
 */
class LocationService : Service() {
    companion object {
        const val CHANNEL = "sharing"
        const val NOTIF_ID = 1
        const val CHECK_MS = 60_000L              // look for "Locate now" once a minute
        const val ROUTINE_MS = 6 * 60 * 60_000L   // routine update every 6 hours
        const val WATCHDOG_MS = 20 * 60_000L      // restart the service if Android stopped it
        const val NETWORK_TIMEOUT_MS = 30_000L
        const val GPS_TIMEOUT_MS = 60_000L
        const val EXTRA_PING = "ping"
        @Volatile var running = false
        @Volatile var lastStatus = "Starting…"

        /** Alarm that fires even in deep sleep: restarts the service if Android stopped it, and sends if overdue. */
        fun scheduleWatchdog(c: Context, delayMs: Long = WATCHDOG_MS) {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, watchdogIntent(c))
        }
        fun cancelWatchdog(c: Context) {
            c.getSystemService(AlarmManager::class.java)?.cancel(watchdogIntent(c))
        }
        private fun watchdogIntent(c: Context) = PendingIntent.getBroadcast(c, 7,
            Intent(c, BootReceiver::class.java).setAction(BootReceiver.ACTION_WATCHDOG),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun start(c: Context) {
            c.startForegroundService(Intent(c, LocationService::class.java))
        }
        fun stop(c: Context) { cancelWatchdog(c); c.stopService(Intent(c, LocationService::class.java)) }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var lm: LocationManager
    // saved on the phone so a restart doesn't trigger an extra send before the 6 hours are up
    private var lastSentAt: Long
        get() = Prefs.lastSent(this)
        set(v) = Prefs.setLastSent(this, v)
    private var fixing = false
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Location sharing", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Prefs.deviceId(this) == null) { stopSelf(); return START_NOT_STICKY }
        val n = notification("Your location is being shared with your family")
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NOTIF_ID, n)
        scheduleWatchdog(this)
        if (!running) {
            running = true
            // keeps the once-a-minute check running with the screen off (the CPU is otherwise idle)
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FamilyLocator:sharing").apply { setReferenceCounted(false); acquire() }
            handler.post(tick)
        } else if (intent?.getBooleanExtra(EXTRA_PING, false) == true && overdue()) {
            routineFix()
        }
        return START_STICKY
    }

    private fun overdue() = System.currentTimeMillis() - lastSentAt >= ROUTINE_MS - 30_000L

    private val tick = object : Runnable {
        override fun run() {
            val id = Prefs.deviceId(this@LocationService); val tok = Prefs.token(this@LocationService)
            if (id == null || tok == null) { stopSelf(); return }
            io.execute {
                try {
                    if (Api.check(id, tok)) handler.post { preciseFix() }
                } catch (e: Api.ApiError) {
                    if (e.message == "Unknown device") handler.post { Prefs.clear(this@LocationService); stop(this@LocationService) }
                } catch (_: Exception) { lastStatus = "Offline, will retry" }
            }
            if (overdue()) routineFix()
            handler.postDelayed(this, CHECK_MS)
        }
    }

    /** Routine update: Wi-Fi / mobile-tower location only (low power). */
    private fun routineFix() {
        val provider = when {
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER // phone has no network location
            else -> { lastStatus = "Location is turned off on this phone"; return }
        }
        oneFix(provider, NETWORK_TIMEOUT_MS) { loc -> if (loc != null) send(loc) else lastStatus = "Could not get location, will retry" }
    }

    /** Parent tapped "Locate now": one GPS fix, falling back to Wi-Fi / tower if GPS can't get one (e.g. indoors). */
    private fun preciseFix() {
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { routineFix(); return }
        oneFix(LocationManager.GPS_PROVIDER, GPS_TIMEOUT_MS) { loc -> if (loc != null) send(loc) else routineFix() }
    }

    /** Turns the provider on just long enough for one reading, then off again. */
    @SuppressLint("MissingPermission")
    private fun oneFix(provider: String, timeoutMs: Long, done: (Location?) -> Unit) {
        if (fixing) return
        fixing = true
        var finished = false
        lateinit var listener: LocationListener
        val finish = { loc: Location? ->
            if (!finished) {
                finished = true; fixing = false
                try { lm.removeUpdates(listener) } catch (_: Exception) {}
                done(loc)
            }
        }
        listener = object : LocationListener {
            override fun onLocationChanged(location: Location) { finish(location) }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) { finish(null) }
        }
        try {
            lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
            handler.postDelayed({ finish(null) }, timeoutMs)
        } catch (e: SecurityException) {
            lastStatus = "Location permission missing"; finish(null)
        } catch (e: Exception) { finish(null) }
    }

    private fun send(loc: Location) {
        val id = Prefs.deviceId(this) ?: return; val tok = Prefs.token(this) ?: return
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        lastSentAt = System.currentTimeMillis()
        io.execute {
            try {
                Api.report(id, tok, loc.latitude, loc.longitude, loc.accuracy, battery)
                lastStatus = "Sharing · last sent " + java.text.DateFormat.getTimeInstance().format(java.util.Date())
            } catch (e: Api.ApiError) {
                if (e.message == "Unknown device") handler.post { Prefs.clear(this); stop(this) }
            } catch (_: Exception) {
                lastSentAt = System.currentTimeMillis() - ROUTINE_MS + 2 * 60_000L // offline: try again in ~2 minutes
                lastStatus = "Offline, will retry"
            }
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Family Locator")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    /** Some phones (Vivo, Xiaomi, Oppo…) kill the service when the app is swiped away: come back shortly after. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (Prefs.deviceId(this) != null) scheduleWatchdog(this, 3_000L)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        running = false
        try { wake?.release() } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        io.shutdown()
        super.onDestroy()
    }
}
