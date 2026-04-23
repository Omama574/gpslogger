package com.omama.gpstestlogger

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.ActivityCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * GPS polling service for interval testing.
 *
 * Mirrors LocationService.kt exactly in:
 *   - FusedLocationProviderClient.requestLocationUpdates with PRIORITY_HIGH_ACCURACY
 *   - LocationRequest.Builder with interval and minUpdateInterval = interval / 2
 *   - PARTIAL_WAKE_LOCK held for the duration of polling
 *   - Two-tier watchdog (30 s tick, tier-1 silent / tier-2 visible) with kickSilentRecovery
 *   - isDozingWithScreenOff suppression for tier-2 notification
 *
 * All events are written immediately to a single persistent CSV file
 * (getExternalFilesDir/gps_log.csv) and flushed on every row, so data
 * survives process kills. Start/Stop are append operations — the file is
 * never overwritten unless the user explicitly clears it.
 */
class GpsLoggerService : Service() {

    companion object {
        const val ACTION_START = "com.omama.gpstestlogger.ACTION_START"
        const val ACTION_STOP  = "com.omama.gpstestlogger.ACTION_STOP"
        const val EXTRA_INTERVAL_MS = "interval_ms"

        // UI-facing flows — observed by MainActivity.
        private val _isLogging = MutableStateFlow(false)
        val isLogging = _isLogging.asStateFlow()

        private val _fixCount = MutableStateFlow(0)
        val fixCount = _fixCount.asStateFlow()

        // Total rows written to file this process lifetime (resets on process kill,
        // but re-synced from actual file line count on each openLogWriter call).
        private val _totalRows = MutableStateFlow(0)
        val totalRows = _totalRows.asStateFlow()

        private val _watchdogEventCount = MutableStateFlow(0)
        val watchdogEventCount = _watchdogEventCount.asStateFlow()

        private val _lastFix = MutableStateFlow<LogEntry?>(null)
        val lastFix = _lastFix.asStateFlow()

        // Persists the user's chosen interval across process kill + START_STICKY restart.
        @Volatile var lastIntervalMs: Long = 10_000L

        fun getLogFile(context: Context): File =
            File(context.getExternalFilesDir(null), "gps_log.csv")

        fun clearLogs(context: Context) {
            getLogFile(context).delete()
            _fixCount.value = 0
            _totalRows.value = 0
            _watchdogEventCount.value = 0
            _lastFix.value = null
        }
    }

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private lateinit var wakeLocks: WakeLockHelper
    private lateinit var notifications: NotificationHelper
    private lateinit var batteryManager: BatteryManager

    private var logWriter: BufferedWriter? = null
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private var isPolling = false

    // The interval the user selected — never changed by watchdog recovery.
    private var userIntervalMs = 10_000L
    // Active interval — temporarily forced to 10 s during tier-2 watchdog recovery,
    // restored to userIntervalMs once the first fix arrives.
    private var currentIntervalMs = 10_000L

    private var lastLocationTimeMs = 0L

    // Watchdog state — identical to LocationService
    private var watchdogRecoveryPending = false
    private var watchdogNotified = false
    private var watchdogRecoveryToken: CancellationTokenSource? = null

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (isPolling) handleWatchdogTick()
            watchdogHandler.postDelayed(this, 30_000L)
        }
    }

    // ============================
    //         LIFECYCLE
    // ============================

    override fun onCreate() {
        super.onCreate()
        wakeLocks = WakeLockHelper(this)
        notifications = NotificationHelper(this)
        notifications.createChannels()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                lastLocationTimeMs = System.currentTimeMillis()

                val isRecovery = watchdogRecoveryPending || watchdogNotified
                if (isRecovery) {
                    watchdogRecoveryPending = false
                    watchdogNotified = false
                    watchdogRecoveryToken?.cancel()
                    watchdogRecoveryToken = null
                    notifications.cancelWatchdog()
                    // Restore user's chosen interval after recovery
                    if (currentIntervalMs != userIntervalMs) {
                        currentIntervalMs = userIntervalMs
                        restartLocationUpdates()
                    }
                }

                result.lastLocation?.let { loc ->
                    appendEntry(loc, if (isRecovery) "WATCHDOG_RECOVERED" else "FIX")
                }

                notifications.notifyForeground(
                    notifications.buildForeground(buildStatusText())
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                userIntervalMs = intent.getLongExtra(EXTRA_INTERVAL_MS, 10_000L)
                currentIntervalMs = userIntervalMs
                lastIntervalMs = userIntervalMs

                val notif = notifications.buildForeground("Starting GPS logger…")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NotificationHelper.FOREGROUND_ID, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    )
                } else {
                    startForeground(NotificationHelper.FOREGROUND_ID, notif)
                }

                openLogWriter()
                appendEvent("SERVICE_START")
                startLocationUpdates()
                _isLogging.value = true
                return START_STICKY
            }
            ACTION_STOP -> {
                appendEvent("SERVICE_STOP")
                stopAll()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (_isLogging.value) {
            val restartIntent = Intent(applicationContext, GpsLoggerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_INTERVAL_MS, lastIntervalMs)
            }
            androidx.core.content.ContextCompat.startForegroundService(applicationContext, restartIntent)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ============================
    //       FILE ENGINE
    // ============================

    private fun openLogWriter() {
        val file = getLogFile(this)
        val needsHeader = !file.exists() || file.length() == 0L
        logWriter = BufferedWriter(FileWriter(file, true)) // always append
        if (needsHeader) {
            logWriter?.write("timestamp,epoch_ms,lat,lon,accuracy_m,interval_ms,battery_pct,provider,event_type\n")
            logWriter?.flush()
        } else {
            // Re-sync total row count from file so the UI is accurate after
            // a process restart (companion object flows reset to 0 on kill).
            val lineCount = try { file.useLines { it.count() } } catch (_: Exception) { 1 }
            _totalRows.value = (lineCount - 1).coerceAtLeast(0) // subtract header
        }
    }

    private fun writeRow(entry: LogEntry) {
        try {
            logWriter?.apply {
                write(
                    "${dateFmt.format(Date(entry.epochMs))}," +
                    "${entry.epochMs}," +
                    "${entry.lat}," +
                    "${entry.lon}," +
                    "${entry.accuracyM}," +
                    "${entry.intervalMs}," +
                    "${entry.batteryPct}," +
                    "${entry.provider}," +
                    "${entry.eventType}\n"
                )
                flush() // each row hits disk immediately — data survives process kills
            }
        } catch (_: Exception) { }
    }

    // ============================
    //       GPS ENGINE
    // ============================

    private fun startLocationUpdates() {
        if (ActivityCompat.checkSelfPermission(
                this, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        // Exact same call pattern as LocationService.startLocationUpdates()
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, currentIntervalMs)
            .setMinUpdateIntervalMillis(currentIntervalMs / 2)
            .build()

        fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        isPolling = true
        lastLocationTimeMs = System.currentTimeMillis()
        wakeLocks.acquireGps()
        watchdogHandler.postDelayed(watchdogRunnable, 30_000L)
    }

    private fun restartLocationUpdates() {
        if (!isPolling) return
        fusedLocationClient.removeLocationUpdates(locationCallback)
        if (ActivityCompat.checkSelfPermission(
                this, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, currentIntervalMs)
            .setMinUpdateIntervalMillis(currentIntervalMs / 2)
            .build()
        fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
    }

    private fun stopAll() {
        if (isPolling) {
            fusedLocationClient.removeLocationUpdates(locationCallback)
            isPolling = false
        }
        watchdogHandler.removeCallbacks(watchdogRunnable)
        watchdogRecoveryToken?.cancel()
        wakeLocks.releaseGps()
        try { logWriter?.close() } catch (_: Exception) { }
        logWriter = null
        _isLogging.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications.cancelForeground()
        notifications.cancelWatchdog()
        stopSelf()
    }

    // ============================
    //     WATCHDOG ENGINE
    //   (identical logic to LocationService.handleWatchdogTick)
    // ============================

    private fun handleWatchdogTick() {
        val now = System.currentTimeMillis()
        val stallMs = now - lastLocationTimeMs
        val tier1Threshold = maxOf(60_000L, currentIntervalMs * 3)
        if (stallMs <= tier1Threshold) return

        val tier2Threshold = maxOf(180_000L, currentIntervalMs * 2)
        val gpsOff = !isGpsProviderEnabled()
        val dozing = isDozingWithScreenOff()

        if (dozing && !gpsOff) {
            // Stalls during true system doze are expected — silent retry only.
            appendEvent("WATCHDOG_DOZE")
            kickSilentRecovery()
            return
        }

        if (stallMs >= tier2Threshold || gpsOff) {
            // Tier 2 — visible notification + force floor interval for recovery
            watchdogNotified = true
            watchdogRecoveryPending = true
            if (currentIntervalMs != 10_000L) {
                currentIntervalMs = 10_000L
            }
            val minutes = (stallMs / 60_000L).coerceAtLeast(1)
            val (title, body) = if (gpsOff) {
                "Location is off" to "Enable location — logging paused until GPS returns."
            } else {
                "Searching for GPS…" to "Still logging — last fix ${minutes}m ago."
            }
            appendEvent(if (gpsOff) "GPS_OFF" else "WATCHDOG_TIER2")
            notifications.showWatchdog(title, body)
            restartLocationUpdates()
            kickSilentRecovery()
        } else {
            // Tier 1 — silent recovery
            watchdogRecoveryPending = true
            appendEvent("WATCHDOG_TIER1")
            restartLocationUpdates()
            kickSilentRecovery()
        }
    }

    private fun kickSilentRecovery() {
        if (ActivityCompat.checkSelfPermission(
                this, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        watchdogRecoveryToken?.cancel()
        val token = CancellationTokenSource()
        watchdogRecoveryToken = token

        try {
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        lastLocationTimeMs = System.currentTimeMillis()
                        if (watchdogRecoveryPending || watchdogNotified) {
                            watchdogRecoveryPending = false
                            watchdogNotified = false
                            notifications.cancelWatchdog()
                            // Restore user interval after successful recovery
                            if (currentIntervalMs != userIntervalMs) {
                                currentIntervalMs = userIntervalMs
                                restartLocationUpdates()
                            }
                        }
                        appendEntry(loc, "WATCHDOG_RECOVERED")
                    }
                }
        } catch (e: SecurityException) {
            appendEvent("WATCHDOG_RECOVERY_FAIL")
        }
    }

    // ============================
    //       UTILITIES
    // ============================

    private fun isGpsProviderEnabled(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun isDozingWithScreenOff(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm.isDeviceIdleMode
    }

    private fun getBatteryPct(): Int =
        batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)

    private fun buildStatusText(): String {
        val intervalLabel = when (userIntervalMs) {
            10_000L -> "10s"
            30_000L -> "30s"
            60_000L -> "1m"
            300_000L -> "5m"
            600_000L -> "10m"
            else -> "${userIntervalMs / 1000}s"
        }
        return "Fixes: ${_fixCount.value}  |  ${intervalLabel}  |  Bat: ${getBatteryPct()}%"
    }

    private fun appendEntry(loc: Location, eventType: String) {
        val entry = LogEntry(
            epochMs = System.currentTimeMillis(),
            lat = loc.latitude,
            lon = loc.longitude,
            accuracyM = loc.accuracy,
            intervalMs = currentIntervalMs,
            batteryPct = getBatteryPct(),
            provider = loc.provider ?: "fused",
            eventType = eventType
        )
        writeRow(entry)
        _totalRows.value = _totalRows.value + 1
        if (eventType == "FIX" || eventType == "WATCHDOG_RECOVERED") {
            _fixCount.value = _fixCount.value + 1
            _lastFix.value = entry
        }
    }

    private fun appendEvent(eventType: String) {
        val entry = LogEntry(
            epochMs = System.currentTimeMillis(),
            lat = 0.0,
            lon = 0.0,
            accuracyM = 0f,
            intervalMs = currentIntervalMs,
            batteryPct = getBatteryPct(),
            provider = "none",
            eventType = eventType
        )
        writeRow(entry)
        _totalRows.value = _totalRows.value + 1
        if (eventType.startsWith("WATCHDOG") || eventType == "GPS_OFF") {
            _watchdogEventCount.value = _watchdogEventCount.value + 1
        }
    }
}
