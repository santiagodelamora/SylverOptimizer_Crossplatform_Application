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
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Lectura de telemetría del sistema.
 *
 * [cpuFrequencyPercent] es la frecuencia actual media de los núcleos activos como porcentaje de su
 * frecuencia máxima. No es el uso de CPU: desde Android 8 las apps no pueden leer /proc/stat. Vale
 * null si no hubo lectura (el dispositivo bloquea cpufreq en sysfs o la lectura falló).
 * [batteryTempCelsius] es la temperatura de la batería (no del SoC); null si el sistema no la informa.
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
    val batteryTempCelsius: Double?
)

/**
 * App usada recientemente según UsageStatsManager. Android no deja que una app vea la RAM de otras,
 * así que la lista muestra el último uso real en vez de una estimación de memoria.
 */
data class RecentAppItem(
    val packageName: String,
    val appName: String,
    val lastUsedMs: Long
)

class SystemMonitorService(private val context: Context) {

    private val activityManager =
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    val logicalCores: Int = Runtime.getRuntime().availableProcessors()
    val cpuModelName: String = readCpuModelName()
    val deviceArchitecture: String = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"

    /** false si el dispositivo no deja leer las frecuencias de CPU en sysfs (la métrica se muestra N/D). */
    val cpuFrequencyReadable: Boolean = readCpuFrequencyPercent() != null

    /** Etiqueta y si se puede abrir, por paquete: cargarlas es lo más costoso de la lista de apps. */
    private data class AppMeta(val label: String, val launchable: Boolean)

    private val appMetaCache = ConcurrentHashMap<String, AppMeta>()

    @Volatile
    private var cachedBatteryTempCelsius: Double? = null

    @Volatile
    private var lastBatteryReadMs: Long = 0L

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

    /**
     * Temperatura de la batería en °C, o null si el sistema no la informa. Cambia despacio, así que se
     * consulta al sistema como mucho cada [BATTERY_REFRESH_INTERVAL_MS] en vez de en cada lectura.
     */
    private fun readBatteryTemperatureCelsius(): Double? {
        val now = SystemClock.elapsedRealtime()
        if (lastBatteryReadMs != 0L && now - lastBatteryReadMs < BATTERY_REFRESH_INTERVAL_MS) {
            return cachedBatteryTempCelsius
        }

        val temperature = try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (rawTemp == null || rawTemp == Int.MIN_VALUE) null else rawTemp / 10.0
        } catch (_: Exception) {
            null
        }

        cachedBatteryTempCelsius = temperature
        lastBatteryReadMs = now
        return temperature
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

    /**
     * Apps que el usuario puede abrir, usadas en las últimas [RECENT_WINDOW_HOURS] horas y no
     * detenidas, de la más reciente a la más antigua. Requiere el permiso Acceso a Uso: sin él
     * devuelve una lista vacía, porque Android no deja saber qué apps están en memoria ni cuánta RAM usan.
     */
    fun getRecentlyUsedApps(limit: Int = 12): List<RecentAppItem> {
        if (!hasUsageStatsPermission()) {
            return emptyList()
        }

        val pm = context.packageManager
        val ownPkg = context.packageName
        val now = System.currentTimeMillis()
        val windowStart = now - RECENT_WINDOW_HOURS * 60L * 60L * 1000L

        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val lastUsedByPackage = mutableMapOf<String, Long>()

            // Los buckets diarios pueden empezar antes de la ventana: se filtra por la fecha de último uso
            usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, windowStart, now)?.forEach { stat ->
                if (stat.packageName != ownPkg && stat.lastTimeUsed >= windowStart) {
                    lastUsedByPackage[stat.packageName] =
                        max(lastUsedByPackage[stat.packageName] ?: 0L, stat.lastTimeUsed)
                }
            }

            lastUsedByPackage.entries
                .sortedByDescending { it.value }
                .asSequence()
                .mapNotNull { (pkg, lastUsed) ->
                    // El estado de detención cambia: se consulta siempre. Etiqueta e ícono van en caché.
                    val app = getApplicationInfoOrNull(pm, pkg) ?: return@mapNotNull null
                    if ((app.flags and ApplicationInfo.FLAG_STOPPED) != 0) {
                        return@mapNotNull null
                    }

                    val meta = appMetaCache.getOrPut(pkg) {
                        val label = try {
                            pm.getApplicationLabel(app).toString()
                        } catch (_: Exception) {
                            pkg.substringAfterLast('.')
                        }
                        AppMeta(label = label, launchable = pm.getLaunchIntentForPackage(pkg) != null)
                    }

                    // Solo apps con ícono para abrir: deja fuera servicios y la interfaz del sistema
                    if (!meta.launchable) {
                        return@mapNotNull null
                    }
                    RecentAppItem(packageName = pkg, appName = meta.label, lastUsedMs = lastUsed)
                }
                .take(limit)
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun getApplicationInfoOrNull(pm: PackageManager, packageName: String): ApplicationInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    companion object {
        /** Ventana de la lista de apps usadas recientemente. */
        const val RECENT_WINDOW_HOURS = 12L

        private const val BATTERY_REFRESH_INTERVAL_MS = 15_000L
    }
}

