package com.omama.gpstestlogger

import android.content.Context
import android.os.PowerManager

class WakeLockHelper(context: Context) {

    private val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val gpsLock: PowerManager.WakeLock = pm.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "GpsTestLogger:GpsWakeLock"
    ).also { it.setReferenceCounted(false) }

    fun acquireGps() {
        if (!gpsLock.isHeld) gpsLock.acquire(4 * 60 * 60 * 1000L)
    }

    fun releaseGps() {
        if (gpsLock.isHeld) gpsLock.release()
    }
}
