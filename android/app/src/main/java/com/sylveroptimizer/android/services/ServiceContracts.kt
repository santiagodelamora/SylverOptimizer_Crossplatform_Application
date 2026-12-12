package com.sylveroptimizer.android.services

/*
 * Contratos de los servicios que usa SylverOptimizerViewModel. Las implementaciones reales usan APIs de
 * Android; los tests del ViewModel usan dobles en memoria.
 */

/** Ajustes persistentes y temas de color. */
interface SettingsStore {
    val themes: List<ColorThemeDefinition>
    val current: AppSettingsData

    fun getThemeById(id: String?): ColorThemeDefinition
    fun saveSettings(updated: AppSettingsData)
    fun resetToDefaults(): AppSettingsData
}

/** Telemetría del sistema y lista de apps usadas recientemente. */
interface SystemMonitor {
    val logicalCores: Int
    val cpuModelName: String
    val deviceArchitecture: String
    val cpuFrequencyReadable: Boolean

    fun getMetricsSnapshot(): SystemMetricsSnapshot
    suspend fun getMetricsSnapshotAsync(): SystemMetricsSnapshot
    fun hasUsageStatsPermission(): Boolean
    fun getRecentlyUsedApps(limit: Int = 12): List<RecentAppItem>
}

/** Solicitudes de cierre de procesos y limpieza de la caché de la app. */
interface RamOptimizer {
    val canCloseOtherApps: Boolean

    suspend fun releaseRamWorkingSetsAsync(): RamOptimizationResult
    suspend fun purgeRamStandbyCacheAsync(): RamOptimizationResult
    suspend fun trimSingleProcess(packageName: String, appName: String): Triple<Boolean, Double, String>
    suspend fun scanAppCacheAsync(): DiskCacheScanResult
    suspend fun cleanAppCacheAsync(): DiskCacheCleanResult
}
