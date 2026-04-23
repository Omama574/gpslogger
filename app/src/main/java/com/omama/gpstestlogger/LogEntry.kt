package com.omama.gpstestlogger

/**
 * One row in the GPS log.
 *
 * eventType values:
 *   FIX                    — normal location fix from requestLocationUpdates
 *   SERVICE_START          — service began polling
 *   SERVICE_STOP           — service stopped
 *   WATCHDOG_TIER1         — silent stall detected; restart fired, no user notification
 *   WATCHDOG_TIER2         — prolonged stall or GPS off; user-visible notification posted
 *   GPS_OFF                — GPS hardware disabled while logging
 *   WATCHDOG_RECOVERED     — first fix after a watchdog event (from callback or one-shot)
 *   WATCHDOG_DOZE          — stall during system doze; suppressed (no notification)
 *   WATCHDOG_RECOVERY_FAIL — one-shot getCurrentLocation failed (SecurityException)
 *
 * For non-FIX events, lat/lon/accuracyM/provider are 0/"none".
 * batteryPct is recorded for every row, including events, so you can correlate
 * GPS stalls with battery-saving behaviour.
 */
data class LogEntry(
    val epochMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val intervalMs: Long,
    val batteryPct: Int,
    val provider: String,
    val eventType: String
)
