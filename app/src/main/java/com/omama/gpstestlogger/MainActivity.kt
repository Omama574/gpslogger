package com.omama.gpstestlogger

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val gpsSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { /* GPS prompt — service handles missing GPS via watchdog if denied */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LoggerScreen(
                        onStartLogging = { intervalMs ->
                            checkAndPromptGps(then = { startLogging(intervalMs) })
                        },
                        onStopLogging = { stopLogging() },
                        onExportCsv = { exportCsv() },
                        onClearLogs = { GpsLoggerService.clearLogs(this) }
                    )
                }
            }
        }
    }

    private fun checkAndPromptGps(then: () -> Unit) {
        val request = LocationSettingsRequest.Builder()
            .addLocationRequest(
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10_000L).build()
            )
            .setAlwaysShow(true)
            .build()
        LocationServices.getSettingsClient(this)
            .checkLocationSettings(request)
            .addOnSuccessListener { then() }
            .addOnFailureListener { e ->
                if (e is ResolvableApiException) {
                    try {
                        gpsSettingsLauncher.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(e.resolution).build()
                        )
                    } catch (_: Exception) {
                        then()
                    }
                } else {
                    then()
                }
            }
    }

    private fun startLogging(intervalMs: Long) {
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Location permission not granted", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, GpsLoggerService::class.java).apply {
            action = GpsLoggerService.ACTION_START
            putExtra(GpsLoggerService.EXTRA_INTERVAL_MS, intervalMs)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopLogging() {
        val intent = Intent(this, GpsLoggerService::class.java).apply {
            action = GpsLoggerService.ACTION_STOP
        }
        startService(intent)
    }

    private fun exportCsv() {
        val logFile = GpsLoggerService.getLogFile(this)
        if (!logFile.exists() || logFile.length() == 0L) {
            Toast.makeText(this, "No data to export yet", Toast.LENGTH_SHORT).show()
            return
        }
        CsvExporter.exportFile(this, logFile).fold(
            onSuccess = { filename ->
                Toast.makeText(this, "Saved to Downloads: $filename", Toast.LENGTH_LONG).show()
            },
            onFailure = { e ->
                Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        )
    }
}

// ============================================================
//   Permission-aware screen — mirrors AppRoot.kt in StationAlarm
// ============================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoggerScreen(
    onStartLogging: (Long) -> Unit,
    onStopLogging: () -> Unit,
    onExportCsv: () -> Unit,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // ---- Permission state ----
    val notificationsRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    var hasFineLocation by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasBackgroundLocation by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
            else true
        )
    }
    var hasNotifications by remember {
        mutableStateOf(
            if (notificationsRequired)
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            else true
        )
    }
    var showBackgroundRationale by remember { mutableStateOf(false) }
    var showNotificationRationale by remember { mutableStateOf(false) }
    var showBatteryDialog by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                !(context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .isIgnoringBatteryOptimizations(context.packageName)
        )
    }

    // Step 1 — fine location + notifications together
    val fineLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        hasFineLocation = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (notificationsRequired) {
            val notifGranted = perms[Manifest.permission.POST_NOTIFICATIONS]
            if (notifGranted != null) {
                hasNotifications = notifGranted
                if (!notifGranted) showNotificationRationale = true
            }
        }
        // Step 2 — ask for background only after fine is granted
        if (hasFineLocation && !hasBackgroundLocation) {
            showBackgroundRationale = true
        }
    }

    // Step 2 — background location (must be a separate request per Android policy)
    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasBackgroundLocation = granted
        showBackgroundRationale = !granted
    }

    // Re-check on every resume (user may have changed permissions in Settings)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasFineLocation = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

                hasBackgroundLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
                else true

                if (notificationsRequired) {
                    hasNotifications = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasNotifications) showNotificationRationale = false
                }

                // Dismiss battery dialog if user granted exemption from Settings
                if (showBatteryDialog && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                    if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
                        showBatteryDialog = false
                    }
                }

                when {
                    !hasFineLocation -> {
                        val perms = mutableListOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                        if (notificationsRequired) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        fineLocationLauncher.launch(perms.toTypedArray())
                    }
                    !hasBackgroundLocation -> showBackgroundRationale = true
                    else -> showBackgroundRationale = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // ---- UI state ----
    val isLogging by GpsLoggerService.isLogging.collectAsStateWithLifecycle()
    val fixCount by GpsLoggerService.fixCount.collectAsStateWithLifecycle()
    val totalRows by GpsLoggerService.totalRows.collectAsStateWithLifecycle()
    val watchdogEventCount by GpsLoggerService.watchdogEventCount.collectAsStateWithLifecycle()
    val lastFix by GpsLoggerService.lastFix.collectAsStateWithLifecycle()

    val intervals = listOf(
        "10 seconds"  to 10_000L,
        "30 seconds"  to 30_000L,
        "1 minute"    to 60_000L,
        "5 minutes"   to 300_000L,
        "10 minutes"  to 600_000L
    )
    var selectedIndex by remember { mutableStateOf(0) }
    var dropdownExpanded by remember { mutableStateOf(false) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val logFile = GpsLoggerService.getLogFile(context)
    val fileHasData = totalRows > 0 || (logFile.exists() && logFile.length() > 0)
    val allPermissionsGranted = hasFineLocation && hasBackgroundLocation

    Box(modifier = Modifier.fillMaxSize()) {

        // ---- Main content ----
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "GPS Test Logger",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(Modifier.height(4.dp))

            // --- Interval picker ---
            ExposedDropdownMenuBox(
                expanded = dropdownExpanded && !isLogging,
                onExpandedChange = { if (!isLogging) dropdownExpanded = !dropdownExpanded }
            ) {
                OutlinedTextField(
                    value = intervals[selectedIndex].first,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Poll Interval") },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded && !isLogging)
                    },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                    enabled = !isLogging
                )
                ExposedDropdownMenu(
                    expanded = dropdownExpanded && !isLogging,
                    onDismissRequest = { dropdownExpanded = false }
                ) {
                    intervals.forEachIndexed { index, (label, _) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = { selectedIndex = index; dropdownExpanded = false }
                        )
                    }
                }
            }

            // --- Permission warning banner ---
            if (!allPermissionsGranted) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Text(
                        text = if (!hasFineLocation)
                            "Location permission required to start logging."
                        else
                            "\"Allow all the time\" location required — GPS won't work with screen off without it.",
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // --- Status card ---
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (isLogging)
                        MaterialTheme.colorScheme.primaryContainer
                    else
                        MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (isLogging) "● LOGGING" else "○ IDLE",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isLogging) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(text = "Fixes: $fixCount", style = MaterialTheme.typography.titleMedium)
                    }
                    if (lastFix != null) {
                        Text("Last fix: ${timeFmt.format(Date(lastFix!!.epochMs))}")
                        Text("Coords: ${"%.6f".format(lastFix!!.lat)}, ${"%.6f".format(lastFix!!.lon)}")
                        Text("Accuracy: ${"%.1f".format(lastFix!!.accuracyM)} m  |  Provider: ${lastFix!!.provider}")
                        Text("Battery at fix: ${lastFix!!.batteryPct}%")
                    } else if (isLogging) {
                        Text("Waiting for first fix…")
                    }
                    if (watchdogEventCount > 0) {
                        Text(
                            text = "Watchdog events: $watchdogEventCount",
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (totalRows > 0) {
                        Text(
                            text = "Total rows in file: $totalRows",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = { onStartLogging(intervals[selectedIndex].second) },
                enabled = !isLogging && allPermissionsGranted,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Start Logging  (${intervals[selectedIndex].first})")
            }

            OutlinedButton(
                onClick = onStopLogging,
                enabled = isLogging,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Stop Logging")
            }

            Button(
                onClick = onExportCsv,
                enabled = fileHasData,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
            ) {
                Text("Export CSV  ($totalRows rows)")
            }

            TextButton(
                onClick = onClearLogs,
                enabled = !isLogging && fileHasData,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Clear Logs")
            }
        }

        // ---- Background location rationale (blocks the UI, same as StationAlarm) ----
        if (showBackgroundRationale && hasFineLocation && !hasBackgroundLocation) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.85f)),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "\"Allow all the time\" Required",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.Black,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "GPS logging needs \"Allow all the time\" to keep polling when the screen is off. Without it, the OS suspends location delivery as soon as the screen turns off — making this test meaningless.",
                            fontSize = 15.sp,
                            color = Color.DarkGray,
                            textAlign = TextAlign.Center,
                            lineHeight = 22.sp
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "• Tap 'Grant Permission' below\n• Select 'Allow all the time'",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.Black
                        )
                        Spacer(Modifier.height(24.dp))
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                } else {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                            data = Uri.fromParts("package", context.packageName, null)
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Grant Permission", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // ---- Notification permission rationale (Android 13+) ----
        if (showNotificationRationale && notificationsRequired && !hasNotifications) {
            AlertDialog(
                onDismissRequest = { showNotificationRationale = false },
                title = { Text("Enable Notifications", fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        "The persistent notification is required to keep the foreground service alive. " +
                        "Without it, the OS will kill the GPS logger within seconds of the screen turning off."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                        )
                    }) { Text("Open Settings", fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { showNotificationRationale = false }) {
                        Text("Not Now", color = Color.Gray)
                    }
                }
            )
        }

        // ---- Battery optimisation exemption prompt ----
        if (showBatteryDialog && allPermissionsGranted) {
            AlertDialog(
                onDismissRequest = { showBatteryDialog = false },
                title = { Text("Disable Battery Optimisation", fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        "Required for GPS to keep polling overnight. " +
                        "Without this, OEM power managers can kill the service even when \"Don't optimise\" is set in Android Settings. " +
                        "Tap Allow on the next screen."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showBatteryDialog = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                            )
                        }
                    }) { Text("Allow", fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { showBatteryDialog = false }) {
                        Text("Skip", color = Color.Gray)
                    }
                }
            )
        }
    }
}
