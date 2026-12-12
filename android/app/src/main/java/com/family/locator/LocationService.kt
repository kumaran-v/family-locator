package com.family.locator

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.AlarmManager
import android.os.PowerManager
import android.os.SystemClock
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Visible foreground service: shows a permanent "Sharing your location" notification
 * while it runs. Sends location when moving, at least every few minutes, and
 * immediately when the parent taps "Locate now".
 */
class LocationService : Service(), LocationListener {
    companion object {
        const val CHANNEL = "sharing"
        const val NOTIF_ID = 1
        const val CHECK_MS = 20_000L         // how often to ask "did the parent request a location?"
        const val HEARTBEAT_MS = 5 * 60_000L // send at least every 5 minutes even when not moving
        const val MIN_MOVE_M = 50f
        @Volatile var running = false
        @Volatile var lastStatus = "Starting…"
        const val EXTRA_PING = "ping"
        const val WATCHDOG_MS = 15 * 60_000L // wake the phone and send a location at least this often

        /** Alarm that fires even in deep sleep; restarts the service if Android killed it and forces a fresh send. */
        fun scheduleWatchdog(c: Context, delayMs: Long = WATCHDOG_MS) {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(c, 7, Intent(c, BootReceiver::class.java).setAction(BootReceiver.ACTION_WATCHDOG),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pi)
        }
        fun cancelWatchdog(c: Context) {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(c, 7, Intent(c, BootReceiver::class.java).setAction(BootReceiver.ACTION_WATCHDOG),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
            am.cancel(pi)
        }

        fun start(c: Context) {
            val i = Intent(c, LocationService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        fun stop(c: Context) { cancelWatchdog(c); c.stopService(Intent(c, LocationService::class.java)) }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var lm: LocationManager
    private var last: Location? = null
    private var lastSent: Location? = null
    private var lastSentAt = 0L
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Location sharing", NotificationManager.IMPORTANCE_LOW))
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Prefs.deviceId(this) == null) { stopSelf(); return START_NOT_STICKY }
        val n = notification("Your location is being shared with your family")
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NOTIF_ID, n)
        scheduleWatchdog(this)
        if (!running) {
            running = true
            // keep the CPU running with the screen off so the request checks keep happening
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FamilyLocator:sharing").apply { setReferenceCounted(false); acquire() }
            try {
                for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                    if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 30_000L, 25f, this, Looper.getMainLooper())
                }
                last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            } catch (e: SecurityException) { lastStatus = "Location permission missing" }
            handler.post(tick)
        } else if (intent?.getBooleanExtra(EXTRA_PING, false) == true) {
            freshFix()
        }
        return START_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            val id = Prefs.deviceId(this@LocationService); val tok = Prefs.token(this@LocationService)
            if (id == null || tok == null) { stopSelf(); return }
            io.execute {
                try {
                    if (Api.check(id, tok)) handler.post { freshFix() }
                } catch (e: Api.ApiError) {
                    if (e.message == "Unknown device") handler.post { Prefs.clear(this@LocationService); stopSelf() }
                } catch (_: Exception) { lastStatus = "Offline, will retry" }
            }
            val l = last
            if (l != null && System.currentTimeMillis() - lastSentAt > HEARTBEAT_MS) send(l)
            handler.postDelayed(this, CHECK_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun freshFix() {
        try {
            val provider = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, null, mainExecutor) { loc -> (loc ?: last)?.let { last = it; send(it) } }
            } else {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, { loc -> last = loc; send(loc) }, Looper.getMainLooper())
            }
        } catch (e: Exception) { last?.let { send(it) } }
    }

    override fun onLocationChanged(loc: Location) {
        val prev = last
        if (prev != null && loc.accuracy > prev.accuracy * 2 && loc.time - prev.time < 60_000) return // ignore a worse fix
        last = loc
        val moved = lastSent?.distanceTo(loc) ?: Float.MAX_VALUE
        if (moved > MIN_MOVE_M) send(loc)
    }

    private fun send(loc: Location) {
        val id = Prefs.deviceId(this) ?: return; val tok = Prefs.token(this) ?: return
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        lastSentAt = System.currentTimeMillis() // avoid duplicate sends while this one is in flight
        io.execute {
            try {
                Api.report(id, tok, loc.latitude, loc.longitude, loc.accuracy, battery)
                lastSent = loc
                lastStatus = "Sharing · last sent " + java.text.DateFormat.getTimeInstance().format(java.util.Date())
            } catch (e: Api.ApiError) {
                if (e.message == "Unknown device") handler.post { Prefs.clear(this); stopSelf() }
            } catch (_: Exception) { lastSentAt = 0; lastStatus = "Offline, will retry" }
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
        try { lm.removeUpdates(this) } catch (_: Exception) {}
        io.shutdown()
        super.onDestroy()
    }
}
