package io.github.bytejuno.thetacore.utility

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.Settings
import io.github.bytejuno.thetacore.sdk.Tool
import java.time.ZoneId
import java.util.Locale

internal fun androidDeviceTools(context: Context): List<Tool> {
    val app = context.applicationContext
    val backend = AndroidDeviceToolsBackend(app)
    return settingsTools(AndroidDeviceSettings(app)) + deviceTools(backend, app::getString) +
        io.github.bytejuno.thetacore.appfunctions.appFunctionTools(app) +
        io.github.bytejuno.thetacore.personal.ActivitySummary(io.github.bytejuno.thetacore.personal.AndroidActivityStore(app)) +
        io.github.bytejuno.thetacore.personal.PersonalSearch(io.github.bytejuno.thetacore.personal.AndroidPersonalStore(app)) +
        io.github.bytejuno.thetacore.calendar.calendarTools(
            io.github.bytejuno.thetacore.calendar.AgendaService(io.github.bytejuno.thetacore.calendar.AndroidAgendaStore(app)))
}

private class AndroidDeviceToolsBackend(private val app: Context) : DeviceToolsBackend {
    @Volatile private var lastTorchOn: Boolean? = null

    override fun readStatus(): DeviceStatusSnapshot {
        val batteryIntent = runCatching {
            app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else null
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val batteryStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = if (batteryIntent == null) null else {
            plugged != 0 ||
                batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
                batteryStatus == BatteryManager.BATTERY_STATUS_FULL && plugged != 0
        }
        val chargeSource = when {
            batteryIntent == null -> "unknown"
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "wireless"
            plugged and BatteryManager.BATTERY_PLUGGED_DOCK != 0 -> "dock"
            else -> "none"
        }
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val batteryTemperatureC = tempTenths?.takeIf { it > -500 && it < 1500 }?.let { it / 10.0 }

        val (netConnected, netTransport, netMetered) = readNetwork()
        val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
        val ringerMode = when (audio?.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_SILENT -> "silent"
            else -> "unknown"
        }
        fun streamPercent(stream: Int): Int? = runCatching {
            val mgr = audio ?: return@runCatching null
            val max = mgr.getStreamMaxVolume(stream)
            if (max <= 0) null else ((mgr.getStreamVolume(stream) * 100) / max).coerceIn(0, 100)
        }.getOrNull()

        val brightnessRaw = runCatching {
            Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()
        val brightnessPercent = brightnessRaw?.takeIf { it in 0..255 }?.let { (it * 100) / 255 }
        val autoBrightness = runCatching {
            Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }.getOrNull()

        val (availMb, totalMb) = runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            (stat.availableBytes / (1024L * 1024L)) to (stat.totalBytes / (1024L * 1024L))
        }.getOrDefault(null to null)

        val flashAvailable = isFlashlightAvailable()
        return DeviceStatusSnapshot(
            batteryPercent = batteryPercent,
            charging = charging,
            chargeSource = chargeSource,
            batteryTemperatureC = batteryTemperatureC,
            networkConnected = netConnected,
            networkTransport = netTransport,
            networkMetered = netMetered,
            ringerMode = ringerMode,
            mediaVolumePercent = streamPercent(AudioManager.STREAM_MUSIC),
            ringVolumePercent = streamPercent(AudioManager.STREAM_RING),
            alarmVolumePercent = streamPercent(AudioManager.STREAM_ALARM),
            notificationVolumePercent = streamPercent(AudioManager.STREAM_NOTIFICATION),
            brightnessPercent = brightnessPercent,
            autoBrightness = autoBrightness,
            storageAvailableMb = availMb,
            storageTotalMb = totalMb,
            flashlightAvailable = flashAvailable,
            flashlightOn = if (flashAvailable) lastTorchOn else false,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            locale = Locale.getDefault().toLanguageTag(),
            timeZone = ZoneId.systemDefault().id,
        )
    }

    private fun readNetwork(): Triple<Boolean, String, Boolean?> = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching Triple(false, "none", null)
        val network = cm.activeNetwork ?: return@runCatching Triple(false, "none", null)
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching Triple(false, "none", null)
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> if (connected) "other" else "none"
        }
        val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        Triple(connected, transport, metered)
    }.getOrDefault(Triple(false, "none", null))

    private fun findTorchCameraId(): String? = runCatching {
        val manager = app.getSystemService(CameraManager::class.java) ?: return@runCatching null
        var fallback: String? = null
        for (id in manager.cameraIdList) {
            val chars = manager.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) continue
            if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                return@runCatching id
            }
            if (fallback == null) fallback = id
        }
        fallback
    }.getOrNull()

    override fun isFlashlightAvailable(): Boolean = findTorchCameraId() != null

    override fun isFlashlightOn(): Boolean? = lastTorchOn

    override fun setFlashlight(enabled: Boolean): FlashlightOutcome {
        val manager = runCatching { app.getSystemService(CameraManager::class.java) }.getOrNull()
            ?: return FlashlightOutcome.UNAVAILABLE
        val cameraId = findTorchCameraId() ?: return FlashlightOutcome.UNAVAILABLE
        return try {
            manager.setTorchMode(cameraId, enabled)
            lastTorchOn = enabled
            if (enabled) FlashlightOutcome.TURNED_ON else FlashlightOutcome.TURNED_OFF
        } catch (error: CameraAccessException) {
            when (error.reason) {
                CameraAccessException.CAMERA_IN_USE,
                CameraAccessException.MAX_CAMERAS_IN_USE,
                -> FlashlightOutcome.CAMERA_BUSY
                else -> FlashlightOutcome.UNAVAILABLE
            }
        } catch (_: SecurityException) {
            FlashlightOutcome.DENIED
        } catch (_: IllegalArgumentException) {
            FlashlightOutcome.UNAVAILABLE
        }
    }

    override fun setAlarm(request: AlarmRequest) {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, request.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, request.minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, request.skipUi)
            request.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            request.vibrate?.let { putExtra(AlarmClock.EXTRA_VIBRATE, it) }
            if (request.daysOfWeek.isNotEmpty()) {
                putIntegerArrayListExtra(
                    AlarmClock.EXTRA_DAYS,
                    ArrayList(request.daysOfWeek.map(::isoDayToCalendarDay)),
                )
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        app.startActivity(intent)
    }

    override fun setTimer(request: TimerRequest) {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, request.durationSeconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, request.skipUi)
            request.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        app.startActivity(intent)
    }

    private fun AudioStreamKind.toAndroidStream(): Int = when (this) {
        AudioStreamKind.MEDIA -> AudioManager.STREAM_MUSIC
        AudioStreamKind.RING -> AudioManager.STREAM_RING
        AudioStreamKind.ALARM -> AudioManager.STREAM_ALARM
        AudioStreamKind.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
    }

    private fun readVolumeFrom(audio: AudioManager): VolumeSnapshot {
        val ringerMode = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_SILENT -> "silent"
            else -> "unknown"
        }
        val streams = AudioStreamKind.entries.map { kind ->
            val androidStream = kind.toAndroidStream()
            val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { audio.getStreamMinVolume(androidStream) }.getOrDefault(0)
            } else 0
            val max = runCatching { audio.getStreamMaxVolume(androidStream) }.getOrDefault(0)
            val current = runCatching { audio.getStreamVolume(androidStream) }.getOrDefault(min)
            VolumeStreamState(
                stream = kind,
                current = current,
                min = min,
                max = max,
                percent = volumeIndexToPercent(current, min, max),
            )
        }
        return VolumeSnapshot(ringerMode = ringerMode, streams = streams)
    }

    private fun isDndPolicyGranted(): Boolean {
        val nm = runCatching { app.getSystemService(NotificationManager::class.java) }.getOrNull() ?: return false
        return runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)
    }

    override fun readVolume(): VolumeSnapshot {
        val audio = app.getSystemService(AudioManager::class.java)
            ?: throw IllegalStateException("AudioManager unavailable")
        return readVolumeFrom(audio)
    }

    override fun setStreamVolumePercent(stream: AudioStreamKind, percent: Int, showUi: Boolean): VolumeChangeResult {
        val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
            ?: return VolumeChangeResult(VolumeActionOutcome.UNAVAILABLE)
        val androidStream = stream.toAndroidStream()
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { audio.getStreamMinVolume(androidStream) }.getOrDefault(0)
        } else 0
        val max = runCatching { audio.getStreamMaxVolume(androidStream) }.getOrDefault(0)
        val target = percentToVolumeIndex(percent, min, max)
        val flags = if (showUi) AudioManager.FLAG_SHOW_UI else 0
        return try {
            audio.setStreamVolume(androidStream, target, flags)
            VolumeChangeResult(VolumeActionOutcome.APPLIED, readVolumeFrom(audio))
        } catch (_: SecurityException) {
            VolumeChangeResult(if (isDndPolicyGranted()) VolumeActionOutcome.DENIED else VolumeActionOutcome.DND_REQUIRED)
        } catch (_: Exception) {
            VolumeChangeResult(VolumeActionOutcome.UNAVAILABLE)
        }
    }

    override fun adjustStreamVolume(stream: AudioStreamKind, directionUp: Boolean, showUi: Boolean): VolumeChangeResult {
        val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
            ?: return VolumeChangeResult(VolumeActionOutcome.UNAVAILABLE)
        val direction = if (directionUp) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        val flags = if (showUi) AudioManager.FLAG_SHOW_UI else 0
        return try {
            audio.adjustStreamVolume(stream.toAndroidStream(), direction, flags)
            VolumeChangeResult(VolumeActionOutcome.APPLIED, readVolumeFrom(audio))
        } catch (_: SecurityException) {
            VolumeChangeResult(if (isDndPolicyGranted()) VolumeActionOutcome.DENIED else VolumeActionOutcome.DND_REQUIRED)
        } catch (_: Exception) {
            VolumeChangeResult(VolumeActionOutcome.UNAVAILABLE)
        }
    }

    override fun setRingerMode(mode: RingerModeKind): VolumeChangeResult {
        val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
            ?: return VolumeChangeResult(VolumeActionOutcome.UNAVAILABLE)
        val target = when (mode) {
            RingerModeKind.NORMAL -> AudioManager.RINGER_MODE_NORMAL
            RingerModeKind.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
            RingerModeKind.SILENT -> AudioManager.RINGER_MODE_SILENT
        }
        return try {
            audio.ringerMode = target
            VolumeChangeResult(VolumeActionOutcome.APPLIED, readVolumeFrom(audio))
        } catch (_: SecurityException) {
            VolumeChangeResult(if (isDndPolicyGranted()) VolumeActionOutcome.DENIED else VolumeActionOutcome.DND_REQUIRED)
        } catch (_: Exception) {
            VolumeChangeResult(VolumeActionOutcome.UNAVAILABLE)
        }
    }

    private fun toInstalledAppInfo(pm: PackageManager, pkg: PackageInfo): InstalledAppInfo {
        val appInfo = pkg.applicationInfo
        val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?: pkg.packageName
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkg.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkg.versionCode.toLong()
        }
        val isSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val launchable = runCatching { pm.getLaunchIntentForPackage(pkg.packageName) != null }.getOrDefault(false)
        val minSdk = appInfo?.let { info ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) info.minSdkVersion else null
        }
        return InstalledAppInfo(
            packageName = pkg.packageName,
            appName = label,
            versionName = pkg.versionName,
            versionCode = versionCode,
            enabled = appInfo?.enabled ?: true,
            isSystem = isSystem,
            launchable = launchable,
            firstInstallTimeMs = pkg.firstInstallTime,
            lastUpdateTimeMs = pkg.lastUpdateTime,
            targetSdk = appInfo?.targetSdkVersion ?: 0,
            minSdk = minSdk,
        )
    }

    override fun getAppInfo(packageName: String): InstalledAppInfo? {
        val pm = app.packageManager
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
        }.getOrNull() ?: return null
        return toInstalledAppInfo(pm, info)
    }

    override fun searchAppInfo(query: String, limit: Int): List<InstalledAppInfo> {
        val pm = app.packageManager
        val packages = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
        }.getOrDefault(emptyList())
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return emptyList()
        return packages.asSequence()
            .map { toInstalledAppInfo(pm, it) }
            .filter { info ->
                info.packageName.lowercase(Locale.ROOT).contains(needle) ||
                    info.appName.lowercase(Locale.ROOT).contains(needle)
            }
            .sortedWith(
                compareBy<InstalledAppInfo>(
                    { it.packageName.lowercase(Locale.ROOT) != needle && it.appName.lowercase(Locale.ROOT) != needle },
                    { !it.appName.lowercase(Locale.ROOT).startsWith(needle) && !it.packageName.lowercase(Locale.ROOT).startsWith(needle) },
                    { !it.launchable },
                    { it.appName.lowercase(Locale.ROOT) },
                ),
            )
            .take(limit)
            .toList()
    }
}
