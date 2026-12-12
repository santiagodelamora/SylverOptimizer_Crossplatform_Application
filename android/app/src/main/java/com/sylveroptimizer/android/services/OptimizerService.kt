package com.sylveroptimizer.android.services

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Resultado de una solicitud de liberación de RAM.
 *
 * killBackgroundProcesses() no informa qué procesos cerró: [closeRequestsSent] cuenta solicitudes
 * enviadas, no apps detenidas, y [freedRamMb] es el aumento medido de memoria disponible (0 si no subió).
 */
data class RamOptimizationResult(
    val success: Boolean,
    val closeRequestsSent: Int,
    val freedRamMb: Double,
    val summaryMessage: String
)

data class DiskCacheScanResult(
    val fileCount: Int,
    val totalSizeMb: Double,
    val detailsMessage: String
)

data class DiskCacheCleanResult(
    val filesDeleted: Int,
    val filesSkipped: Int,
    val freedDiskMb: Double,
    val summaryMessage: String
)

class OptimizerService(private val context: Context) : RamOptimizer {

    private val activityManager =
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    /**
     * true si el sistema permite cerrar procesos en segundo plano de otras apps. Desde Android 14
     * (API 34), killBackgroundProcesses() solo afecta a la propia app, sin importar el targetSdk.
     */
    override val canCloseOtherApps: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    private fun unsupportedResult() = RamOptimizationResult(
        success = false,
        closeRequestsSent = 0,
        freedRamMb = 0.0,
        summaryMessage = UNSUPPORTED_MESSAGE
    )

    private fun getAvailableMemoryBytes(): Long {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        return memInfo.availMem
    }

    /**
     * Espera a que el sistema termine de cerrar procesos y devuelve cuánto subió la memoria
     * disponible desde [availBeforeBytes]. killBackgroundProcesses() actúa de forma asíncrona y no
     * informa qué cerró; la medición incluye cualquier otro cambio del sistema en ese intervalo.
     */
    private suspend fun measureAvailableGainMb(availBeforeBytes: Long): Double {
        delay(MEMORY_SETTLE_DELAY_MS)
        val availAfter = getAvailableMemoryBytes()
        return if (availAfter > availBeforeBytes) {
            (availAfter - availBeforeBytes).toDouble() / BYTES_PER_MB
        } else {
            0.0
        }
    }

    private fun describeCloseRequest(prefix: String, gainMb: Double): String {
        return if (gainMb >= MIN_REPORTED_GAIN_MB) {
            String.format(Locale.US, "%s Memoria disponible: +%.1f MB.", prefix, gainMb)
        } else {
            "$prefix Android no liberó memoria medible."
        }
    }

    /**
     * Pide a Android que cierre los procesos en segundo plano de las apps no detenidas mediante
     * ActivityManager.killBackgroundProcesses() y mide cuánto subió la memoria disponible.
     */
    override suspend fun releaseRamWorkingSetsAsync(): RamOptimizationResult = withContext(Dispatchers.IO) {
        if (!canCloseOtherApps) {
            return@withContext unsupportedResult()
        }

        val availBefore = getAvailableMemoryBytes()
        var requestsSent = 0
        val ownPackage = context.packageName

        try {
            val pm = context.packageManager
            val installed = pm.getInstalledApplications(0)

            for (app in installed) {
                val isStopped = (app.flags and ApplicationInfo.FLAG_STOPPED) != 0
                val isPersistent = (app.flags and ApplicationInfo.FLAG_PERSISTENT) != 0

                if (app.packageName == ownPackage || isPersistent || isStopped) {
                    continue
                }

                try {
                    activityManager.killBackgroundProcesses(app.packageName)
                    requestsSent++
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }

        val gainMb = measureAvailableGainMb(availBefore)
        val summary = describeCloseRequest(
            String.format(
                Locale.US,
                "Solicitud de cierre enviada a %d apps en 2º plano.",
                requestsSent
            ),
            gainMb
        )

        RamOptimizationResult(
            success = true,
            closeRequestsSent = requestsSent,
            freedRamMb = gainMb,
            summaryMessage = summary
        )
    }

    /**
     * Pide a Android que cierre los procesos en caché de las apps de usuario no detenidas y mide
     * cuánto subió la memoria disponible.
     */
    override suspend fun purgeRamStandbyCacheAsync(): RamOptimizationResult = withContext(Dispatchers.IO) {
        if (!canCloseOtherApps) {
            return@withContext unsupportedResult()
        }

        val availBefore = getAvailableMemoryBytes()
        var requestsSent = 0
        val ownPackage = context.packageName

        try {
            val pm = context.packageManager
            val apps = pm.getInstalledApplications(0)
            for (app in apps) {
                if (app.packageName != ownPackage &&
                    (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 &&
                    (app.flags and ApplicationInfo.FLAG_STOPPED) == 0
                ) {
                    try {
                        activityManager.killBackgroundProcesses(app.packageName)
                        requestsSent++
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }

        val gainMb = measureAvailableGainMb(availBefore)
        val msg = describeCloseRequest(
            String.format(
                Locale.US,
                "Solicitud de cierre enviada a %d apps de usuario en caché.",
                requestsSent
            ),
            gainMb
        )

        RamOptimizationResult(
            success = true,
            closeRequestsSent = requestsSent,
            freedRamMb = gainMb,
            summaryMessage = msg
        )
    }

    /**
     * Pide a Android que cierre los procesos en segundo plano de una app y mide cuánto subió la
     * memoria disponible. Devuelve false solo si la solicitud no se pudo enviar.
     */
    override suspend fun trimSingleProcess(
        packageName: String,
        appName: String
    ): Triple<Boolean, Double, String> = withContext(Dispatchers.IO) {
        if (!canCloseOtherApps) {
            return@withContext Triple(false, 0.0, UNSUPPORTED_MESSAGE)
        }

        val before = getAvailableMemoryBytes()
        try {
            activityManager.killBackgroundProcesses(packageName)
        } catch (ex: Exception) {
            return@withContext Triple(
                false,
                0.0,
                "No se pudo enviar la solicitud de cierre a '$appName': ${ex.message}"
            )
        }

        val gainMb = measureAvailableGainMb(before)
        Triple(true, gainMb, describeCloseRequest("Solicitud de cierre enviada a '$appName'.", gainMb))
    }

    /**
     * Carpetas de caché de esta app. Una app normal no puede limpiar la caché de otras apps; para
     * eso está el gestor de almacenamiento del sistema. codeCacheDir no se incluye: guarda código
     * optimizado que la app puede estar usando.
     */
    private fun getOwnCacheDirectories(): List<File> {
        val dirs = mutableListOf<File>()
        context.cacheDir?.let { if (it.exists()) dirs.add(it) }
        context.externalCacheDirs?.forEach { dir ->
            if (dir != null && dir.exists()) {
                dirs.add(dir)
            }
        }
        return dirs
    }

    /**
     * Mide la caché de SylverOptimizer (interna y externa).
     */
    override suspend fun scanAppCacheAsync(): DiskCacheScanResult = withContext(Dispatchers.IO) {
        var count = 0
        var totalBytes = 0L

        for (dir in getOwnCacheDirectories()) {
            val (c, b) = scanDirectorySafe(dir)
            count += c
            totalBytes += b
        }

        val mb = totalBytes.toDouble() / (1024.0 * 1024.0)
        val details = String.format(
            Locale.US,
            "Caché de SylverOptimizer: %.2f MB en %d archivos.",
            mb,
            count
        )

        DiskCacheScanResult(
            fileCount = count,
            totalSizeMb = mb,
            detailsMessage = details
        )
    }

    private fun scanDirectorySafe(dir: File): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        try {
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory) {
                    val (subCount, subBytes) = scanDirectorySafe(child)
                    count += subCount
                    bytes += subBytes
                } else if (child.isFile) {
                    count++
                    bytes += child.length()
                }
            }
        } catch (_: Exception) {
        }
        return count to bytes
    }

    /**
     * Borra la caché de SylverOptimizer (interna y externa).
     */
    override suspend fun cleanAppCacheAsync(): DiskCacheCleanResult = withContext(Dispatchers.IO) {
        var deleted = 0
        var skipped = 0
        var freedBytes = 0L

        for (dir in getOwnCacheDirectories()) {
            val res = cleanDirectorySafe(dir, deleteRoot = false)
            deleted += res.first
            skipped += res.second
            freedBytes += res.third
        }

        val freedMb = freedBytes.toDouble() / (1024.0 * 1024.0)
        val msg = String.format(
            Locale.US,
            "Caché de SylverOptimizer limpiada: %.2f MB eliminados (%d archivos borrados, %d omitidos).",
            freedMb,
            deleted,
            skipped
        )

        DiskCacheCleanResult(
            filesDeleted = deleted,
            filesSkipped = skipped,
            freedDiskMb = freedMb,
            summaryMessage = msg
        )
    }

    private fun cleanDirectorySafe(dir: File, deleteRoot: Boolean): Triple<Int, Int, Long> {
        var deleted = 0
        var skipped = 0
        var freedBytes = 0L

        try {
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory) {
                    val sub = cleanDirectorySafe(child, deleteRoot = true)
                    deleted += sub.first
                    skipped += sub.second
                    freedBytes += sub.third
                } else {
                    val len = child.length()
                    if (child.delete()) {
                        freedBytes += len
                        deleted++
                    } else {
                        skipped++
                    }
                }
            }

            if (deleteRoot) {
                dir.delete()
            }
        } catch (_: Exception) {
        }

        return Triple(deleted, skipped, freedBytes)
    }

    companion object {
        /** Tiempo para que el sistema termine de cerrar procesos antes de medir la memoria. */
        private const val MEMORY_SETTLE_DELAY_MS = 750L

        /** Por debajo de este aumento se informa que no hubo memoria liberada medible. */
        private const val MIN_REPORTED_GAIN_MB = 0.1

        private const val BYTES_PER_MB = 1024.0 * 1024.0

        private const val UNSUPPORTED_MESSAGE =
            "Android 14 o superior no permite que una app cierre procesos de otras apps: " +
                "el sistema los administra y libera la RAM cuando la necesita."
    }
}

