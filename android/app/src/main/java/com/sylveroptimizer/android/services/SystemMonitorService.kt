package com.sylveroptimizer.android.services

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * Lectura de telemetría del sistema.
 *
 * [cpuFrequencyPercent] es la frecuencia actual media de los núcleos activos como porcentaje de su
 * frecuencia máxima. No es el uso de CPU: desde Android 8 las apps no pueden leer /proc/stat. Vale
 * null si no hay lectura (antes de la primera o si el dispositivo bloquea cpufreq en sysfs).
 */
data class SystemMetricsSnapshot(
    val cpuFrequencyPercent: Double?,
    val ramUsagePercent: Double,
    val totalRamGb: Double,
    val usedRamGb: Double,
    val availableRamGb: Double,
    val systemCacheGb: Double,
    val swapUsedGb: Double,
    val swapTotalGb: Double,
    val availableRamBytes: Long,
    val systemCacheBytes: Long,
    val activePackageCount: Int,
    val threadCount: Int,
    val batteryTempCelsius: Double
)

data class ProcessMemoryItem(
    val packageName: String,
    val appName: String,
    val estimatedMb: Double,
    val formattedRam: String,
    val isSystemApp: Boolean
)

class SystemMonitorService(private val context: Context) {

    private val activityManager =
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    val logicalCores: Int = Runtime.getRuntime().availableProcessors()
    val cpuModelName: String = readCpuModelName()
    val deviceArchitecture: String = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"

    /** false si el dispositivo no deja leer las frecuencias de CPU en sysfs (la métrica se muestra N/D). */
    val cpuFrequencyReadable: Boolean = readCpuFrequencyPercent() != null

    @Volatile
    private var cachedActivePackageCount: Int = 24
    @Volatile
    private var lastPackageCountTimeMs: Long = 0L

    fun invalidatePackageCache() {
        lastPackageCountTimeMs = 0L
    }

    fun createInitialSnapshot(): SystemMetricsSnapshot {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val totalBytes = memInfo.totalMem.coerceAtLeast(1L)
        val availBytes = memInfo.availMem.coerceAtLeast(0L)
        val usedBytes = (totalBytes - availBytes).coerceAtLeast(0L)
        val ramPercent = (usedBytes.toDouble() * 100.0 / totalBytes.toDouble()).coerceIn(0.0, 100.0)
        val bytesPerGb = 1024.0 * 1024.0 * 1024.0

        return SystemMetricsSnapshot(
            cpuFrequencyPercent = null,
            ramUsagePercent = ramPercent,
            totalRamGb = totalBytes / bytesPerGb,
            usedRamGb = usedBytes / bytesPerGb,
            availableRamGb = availBytes / bytesPerGb,
            systemCacheGb = 0.0,
            swapUsedGb = 0.0,
            swapTotalGb = 0.0,
            availableRamBytes = availBytes,
            systemCacheBytes = 0L,
            activePackageCount = cachedActivePackageCount,
            threadCount = (logicalCores * 3),
            batteryTempCelsius = 32.0
        )
    }

    suspend fun getMetricsSnapshotAsync(): SystemMetricsSnapshot = withContext(Dispatchers.IO) {
        getMetricsSnapshot()
    }

    fun hasUsageStatsPermission(): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun getMetricsSnapshot(): SystemMetricsSnapshot {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val totalBytes = memInfo.totalMem.coerceAtLeast(1L)
        val availBytes = memInfo.availMem.coerceAtLeast(0L)
        val usedBytes = (totalBytes - availBytes).coerceAtLeast(0L)
        val ramPercent = (usedBytes.toDouble() * 100.0 / totalBytes.toDouble()).coerceIn(0.0, 100.0)

        val procMem = readProcMemInfo()
        val cachedBytes = procMem.cachedPlusBuffersBytes
        val swapTotalBytes = procMem.swapTotalBytes
        val swapUsedBytes = (procMem.swapTotalBytes - procMem.swapFreeBytes).coerceAtLeast(0L)

        val cpuFrequencyPercent = readCpuFrequencyPercent()
        val batteryTemp = readBatteryTemperatureCelsius()
        val threads = readActiveThreadCount()
        val activeApps = countActiveBackgroundPackages()

        val bytesPerGb = 1024.0 * 1024.0 * 1024.0

        return SystemMetricsSnapshot(
            cpuFrequencyPercent = cpuFrequencyPercent,
            ramUsagePercent = ramPercent,
            totalRamGb = totalBytes / bytesPerGb,
            usedRamGb = usedBytes / bytesPerGb,
            availableRamGb = availBytes / bytesPerGb,
            systemCacheGb = cachedBytes / bytesPerGb,
            swapUsedGb = swapUsedBytes / bytesPerGb,
            swapTotalGb = swapTotalBytes / bytesPerGb,
            availableRamBytes = availBytes,
            systemCacheBytes = cachedBytes,
            activePackageCount = activeApps,
            threadCount = threads,
            batteryTempCelsius = batteryTemp
        )
    }

    /**
     * Frecuencia actual media de los núcleos activos como porcentaje de su frecuencia máxima,
     * leída de /sys/devices/system/cpu/cpuX/cpufreq/ sin root. No es el uso de CPU. Los núcleos
     * apagados o ilegibles se omiten; devuelve null si no se pudo leer ninguno.
     */
    private fun readCpuFrequencyPercent(): Double? {
        var ratioSum = 0.0
        var readableCores = 0

        for (core in 0 until logicalCores) {
            try {
                val curFile = File("/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq")
                val maxFile = File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq")
                if (!curFile.canRead() || !maxFile.canRead()) {
                    continue
                }

                val curFreq = curFile.readText().trim().toLongOrNull() ?: continue
                val maxFreq = maxFile.readText().trim().toLongOrNull() ?: continue
                if (maxFreq > 0L) {
                    ratioSum += (curFreq.toDouble() / maxFreq.toDouble()).coerceIn(0.0, 1.0)
                    readableCores++
                }
            } catch (_: Exception) {
            }
        }

        return if (readableCores > 0) ratioSum / readableCores * 100.0 else null
    }

    private fun readBatteryTemperatureCelsius(): Double {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 320) ?: 320
            rawTemp / 10.0
        } catch (_: Exception) {
            32.0
        }
    }

    private data class ProcMemData(
        val cachedPlusBuffersBytes: Long,
        val swapTotalBytes: Long,
        val swapFreeBytes: Long
    )

    private fun readProcMemInfo(): ProcMemData {
        var cachedKb = 0L
        var buffersKb = 0L
        var swapTotalKb = 0L
        var swapFreeKb = 0L

        try {
            val file = File("/proc/meminfo")
            if (file.canRead()) {
                file.forEachLine { line ->
                    when {
                        line.startsWith("Cached:") -> cachedKb = extractKbValue(line)
                        line.startsWith("Buffers:") -> buffersKb = extractKbValue(line)
                        line.startsWith("SwapTotal:") -> swapTotalKb = extractKbValue(line)
                        line.startsWith("SwapFree:") -> swapFreeKb = extractKbValue(line)
                    }
                }
            }
        } catch (_: Exception) {
        }

        return ProcMemData(
            cachedPlusBuffersBytes = (cachedKb + buffersKb) * 1024L,
            swapTotalBytes = swapTotalKb * 1024L,
            swapFreeBytes = swapFreeKb * 1024L
        )
    }

    private fun extractKbValue(line: String): Long {
        return line.substringAfter(':')
            .trim()
            .split(Regex("\\s+"))
            .firstOrNull()
            ?.toLongOrNull() ?: 0L
    }

    private fun readCpuModelName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val soc = Build.SOC_MODEL
            if (!soc.isNullOrBlank() && !soc.equals("unknown", ignoreCase = true)) {
                return "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} • $soc"
            }
        }

        try {
            val cpuInfo = File("/proc/cpuinfo")
            if (cpuInfo.canRead()) {
                val detected = cpuInfo.useLines { lines ->
                    lines.firstNotNullOfOrNull { line ->
                        if (line.startsWith("Hardware", ignoreCase = true) ||
                            line.startsWith("model name", ignoreCase = true)
                        ) {
                            line.substringAfter(':').trim().takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                    }
                }
                if (detected != null) {
                    return detected
                }
            }
        } catch (_: Exception) {
        }

        return "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} (${Build.HARDWARE})"
    }

    private fun readActiveThreadCount(): Int {
        try {
            val statusFile = File("/proc/self/status")
            if (statusFile.canRead()) {
                val parsed = statusFile.useLines { lines ->
                    lines.firstNotNullOfOrNull { line ->
                        if (line.startsWith("Threads:")) {
                            line.substringAfter(':').trim().toIntOrNull()
                        } else {
                            null
                        }
                    }
                }
                if (parsed != null && parsed > 0) {
                    return parsed.coerceAtLeast(logicalCores * 3)
                }
            }
        } catch (_: Exception) {
        }
        return Thread.activeCount().coerceAtLeast(logicalCores * 3)
    }

    private fun countActiveBackgroundPackages(): Int {
        val now = System.currentTimeMillis()
        if ((now - lastPackageCountTimeMs) in 1L..4_000L) {
            return cachedActivePackageCount
        }
        return try {
            val pm = context.packageManager
            val apps = pm.getInstalledApplications(0)
            val count = apps.count { app ->
                (app.flags and ApplicationInfo.FLAG_STOPPED) == 0 &&
                    app.packageName != context.packageName
            }.coerceAtLeast(0)
            cachedActivePackageCount = count
            lastPackageCountTimeMs = now
            count
        } catch (_: Exception) {
            cachedActivePackageCount
        }
    }

    /**
     * Obtiene las aplicaciones activas / en caché con mayor impacto en memoria.
     * Utiliza UsageStatsManager si el permiso está activo, o la lista de paquetes activos no detenidos.
     */
    fun getTopRamProcesses(limit: Int = 12): List<ProcessMemoryItem> {
        val pm = context.packageManager
        val ownPkg = context.packageName
        val results = mutableListOf<ProcessMemoryItem>()
        val now = System.currentTimeMillis()
        val hasUsage = hasUsageStatsPermission()

        try {
            val recentPackages = mutableMapOf<String, Long>()
            if (hasUsage) {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                val stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY,
                    now - 1000L * 60L * 60L * 12L,
                    now
                )
                stats?.forEach { stat ->
                    if (stat.packageName != ownPkg && stat.lastTimeUsed > 0) {
                        recentPackages[stat.packageName] = max(
                            recentPackages[stat.packageName] ?: 0L,
                            stat.lastTimeUsed
                        )
                    }
                }
            }

            val installedApps = pm.getInstalledApplications(0)
            val activeCandidates = installedApps.filter { app ->
                if (app.packageName == ownPkg || (app.flags and ApplicationInfo.FLAG_STOPPED) != 0) {
                    false
                } else if (hasUsage && recentPackages.isNotEmpty()) {
                    recentPackages.containsKey(app.packageName)
                } else {
                    (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                }
            }

            for (app in activeCandidates) {
                val label = try {
                    pm.getApplicationLabel(app).toString()
                } catch (_: Exception) {
                    app.packageName.substringAfterLast('.')
                }

                val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val apkFile = try {
                    File(app.sourceDir ?: "")
                } catch (_: Exception) {
                    null
                }
                val apkMb = if (apkFile != null && apkFile.exists()) {
                    apkFile.length().toDouble() / (1024.0 * 1024.0)
                } else {
                    42.0
                }

                val recencyBoost = if (recentPackages.containsKey(app.packageName)) 1.35 else 0.85
                val estimatedWorkingSetMb = ((apkMb * 1.4 + 48.0) * recencyBoost).coerceIn(28.0, 680.0)

                results.add(
                    ProcessMemoryItem(
                        packageName = app.packageName,
                        appName = label,
                        estimatedMb = estimatedWorkingSetMb,
                        formattedRam = String.format(Locale.US, "%.1f MB", estimatedWorkingSetMb),
                        isSystemApp = isSystem
                    )
                )
            }
        } catch (_: Exception) {
        }

        return results
            .sortedWith(
                compareByDescending<ProcessMemoryItem> { !it.isSystemApp }
                    .thenByDescending { it.estimatedMb }
            )
            .take(limit)
    }
}

