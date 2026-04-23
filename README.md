# GpsTestLogger

A minimal Android app for testing GPS polling resilience overnight on real devices.

## What it does

- Polls GPS at a user-selected interval (10s / 30s / 1m / 5m / 10m)
- Logs every fix to a persistent, append-only CSV in the app's external files directory
- Runs as a foreground service with a persistent notification; continues after the screen is off
- Survives OEM process killers via `START_STICKY` + `onTaskRemoved` restart
- Two-tier watchdog (mirrors StationAlarm's `LocationService`): silent tier-1 recovery, visible tier-2 alert
- Exports the log CSV to the Downloads folder via the Export button

## CSV columns

| Column | Description |
|---|---|
| `timestamp` | Human-readable `yyyy-MM-dd HH:mm:ss.SSS` |
| `epoch_ms` | Unix epoch milliseconds |
| `lat` | Latitude (0.0 for event-only rows) |
| `lon` | Longitude (0.0 for event-only rows) |
| `accuracy_m` | Horizontal accuracy in metres |
| `interval_ms` | Active poll interval at time of row |
| `battery_pct` | Battery percentage at time of row |
| `provider` | `fused` / `gps` / `network` / `none` |
| `event_type` | `FIX`, `SERVICE_START`, `SERVICE_STOP`, `WATCHDOG_TIER1`, `WATCHDOG_TIER2`, `WATCHDOG_RECOVERED`, `WATCHDOG_DOZE`, `WATCHDOG_RECOVERY_FAIL`, `GPS_OFF` |

## Setup

1. Install the debug APK on your test device
2. Grant **Allow all the time** location permission when prompted (required for GPS with screen off)
3. Grant notification permission (Android 13+)
4. Grant battery optimisation exemption when prompted (bypasses OEM power manager layers)
5. Select an interval and tap **Start Logging**
6. Lock the phone and leave it overnight
7. In the morning, tap **Export CSV** and pull the file from Downloads

## Build

```bash
./gradlew assembleDebug
```

Requires Android Studio Meerkat or later (AGP 8.13+, Gradle 8.13).

## Why this exists

Used to diagnose GPS polling gaps on OEM devices (MIUI, One UI, ColorOS) where standard
battery optimisation exemption in Android Settings is insufficient. The event_type column
reveals whether gaps are caused by watchdog stalls, Doze mode, or silent process kills.
