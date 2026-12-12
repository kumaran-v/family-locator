package com.family.locator

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts sharing after the phone reboots (only if this phone has joined a family). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED && Prefs.deviceId(c) != null) {
            try { LocationService.start(c) } catch (_: Exception) { }
        }
    }
}
