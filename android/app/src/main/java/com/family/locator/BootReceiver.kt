package com.family.locator

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Starts sharing after the phone reboots, and handles the watchdog alarm that wakes the
 * phone every 15 minutes: it restarts sharing if Android stopped it and sends a fresh location.
 * Does nothing if this phone has not joined a family (or left it).
 */
class BootReceiver : BroadcastReceiver() {
    companion object { const val ACTION_WATCHDOG = "com.family.locator.WATCHDOG" }

    override fun onReceive(c: Context, i: Intent) {
        if (Prefs.deviceId(c) == null) return
        when (i.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, ACTION_WATCHDOG -> {
                // schedule the next one first, in case starting the service is refused
                LocationService.scheduleWatchdog(c)
                try {
                    val s = Intent(c, LocationService::class.java).putExtra(LocationService.EXTRA_PING, i.action == ACTION_WATCHDOG)
                    c.startForegroundService(s)
                } catch (_: Exception) { }
            }
        }
    }
}
