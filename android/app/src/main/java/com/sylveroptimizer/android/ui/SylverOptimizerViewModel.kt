package com.sylveroptimizer.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sylveroptimizer.android.services.AppSettingsData
import com.sylveroptimizer.android.services.AutoOptimizePolicy
import com.sylveroptimizer.android.services.ColorThemeDefinition
import com.sylveroptimizer.android.services.RamOptimizer
import com.sylveroptimizer.android.services.RecentAppItem
import com.sylveroptimizer.android.services.SettingsStore
import com.sylveroptimizer.android.services.SystemMetricsSnapshot
import com.sylveroptimizer.android.services.SystemMonitor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** Puntos de los historiales de RAM y CPU (60 lecturas). */
internal const val HISTORY_MAX_POINTS = 60

/** Cada cuánto se refresca la lista de apps desde el ciclo de telemetría. */
internal const val APP_LIST_REFRESH_INTERVAL_MS = 30_000L

/** Entradas que conserva el registro de eventos. */
internal const val ACTIVITY_LOG_MAX_ENTRIES = 100

/** "312.5 MB" o "1.25 GB". */
internal fun formatSessionCounter(mb: Double): String {
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}

/**
 * Estado y lógica de la pantalla principal: telemetría, acciones de RAM y caché, auto-optimización,
 * ajustes y registro de eventos. La pantalla de Compose solo muestra este estado y abre pantallas del
 * sistema (Ajustes, gestor de almacenamiento), que necesitan un Context de UI.
 */
class SylverOptimizerViewModel(
    private val settingsStore: SettingsStore,
    private val monitor: SystemMonitor,
    private val optimizer: RamOptimizer,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) : ViewModel() {

    /** Android 14+ no permite cerrar procesos de otras apps: esas acciones se ocultan. */
    val canCloseOtherApps: Boolean = optimizer.canCloseOtherApps

    val themes: List<ColorThemeDefinition> get() = settingsStore.themes
    val logicalCores: Int get() = monitor.logicalCores
    val cpuModelName: String get() = monitor.cpuModelName
    val deviceArchitecture: String get() = monitor.deviceArchitecture
    val cpuFrequencyReadable: Boolean get() = monitor.cpuFrequencyReadable

    var currentSettings: AppSettingsData by mutableStateOf(settingsStore.current)
        private set

    var activeTheme: ColorThemeDefinition by mutableStateOf(settingsStore.getThemeById(settingsStore.current.themeId))
        private set

    // Primera lectura real y síncrona, para no mostrar valores inventados al abrir la app
    var snapshot: SystemMetricsSnapshot by mutableStateOf(monitor.getMetricsSnapshot())
        private set

    private val _ramHistory = mutableStateListOf<Double>().apply { repeat(HISTORY_MAX_POINTS) { add(0.0) } }
    val ramHistory: List<Double> get() = _ramHistory

    private val _cpuHistory = mutableStateListOf<Double>().apply { repeat(HISTORY_MAX_POINTS) { add(0.0) } }
    val cpuHistory: List<Double> get() = _cpuHistory

    private val _activityLog = mutableStateListOf<String>()
    val activityLog: List<String> get() = _activityLog

    private val _recentApps = mutableStateListOf<RecentAppItem>()
    val recentApps: List<RecentAppItem> get() = _recentApps

    var sessionFreedRamMb: Double by mutableDoubleStateOf(0.0)
        private set

    var sessionCleanedCacheMb: Double by mutableDoubleStateOf(0.0)
        private set

    var diskCacheSizeText: String by mutableStateOf("Calculando...")
        private set

    var lastActionBannerText: String by mutableStateOf(
        if (canCloseOtherApps) {
            "Listo para liberar memoria RAM en 2º plano, purgar apps en espera y limpiar la caché de la app."
        } else {
            "Listo para monitorear la memoria y la CPU. Para liberar espacio, usa el gestor de almacenamiento de Android."
        }
    )
        private set

    var isBusy: Boolean by mutableStateOf(false)
        private set

    var hasUsageAccess: Boolean by mutableStateOf(monitor.hasUsageStatsPermission())
        private set

    private val autoOptimizePolicy = AutoOptimizePolicy()
    private var lastListRefreshMs = clockMs()

    init {
        addLog("SylverOptimizer iniciado en Android. Monitoreando RAM (/proc/meminfo) y frecuencias de CPU.")
        addLog(
            if (hasUsageAccess) {
                "Permiso de Acceso a Uso activo: lista de apps usadas recientemente habilitada."
            } else {
                "Sin permiso de Acceso a Uso: concédelo arriba a la derecha para ver las apps usadas recientemente."
            }
        )
        if (!canCloseOtherApps) {
            addLog("Android 14 o superior: liberar RAM de otras apps no está disponible; el sistema administra los procesos en 2º plano.")
        }
        if (!monitor.cpuFrequencyReadable) {
            addLog("Este dispositivo no permite leer la frecuencia de la CPU (cpufreq en sysfs): se muestra N/D.")
        }

        viewModelScope.launch {
            refreshRecentApps()
            val initialScan = optimizer.scanAppCacheAsync()
            diskCacheSizeText = String.format(Locale.US, "%.2f MB", initialScan.totalSizeMb)
        }
    }

    fun addLog(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(clockMs()))
        _activityLog.add(0, "[$time] $message")
        while (_activityLog.size > ACTIVITY_LOG_MAX_ENTRIES) {
            _activityLog.removeAt(_activityLog.lastIndex)
        }
    }

    fun clearLog() {
        _activityLog.clear()
        addLog("Registro de eventos limpiado.")
    }

    // =========================================================================
    // TELEMETRÍA
    // =========================================================================

    /**
     * Ciclo de telemetría. La pantalla lo ejecuta con repeatOnLifecycle(STARTED), así que se pausa
     * cuando la app pasa a segundo plano. El intervalo se lee en cada vuelta.
     */
    suspend fun runTelemetry() {
        while (coroutineContext.isActive) {
            telemetryTick()
            delay(currentSettings.telemetryIntervalMs.toLong())
        }
    }

    /** Una lectura de telemetría: historiales, refresco periódico de la lista y auto-optimización. */
    internal suspend fun telemetryTick() {
        val snap = monitor.getMetricsSnapshotAsync()
        snapshot = snap

        if (_ramHistory.size >= HISTORY_MAX_POINTS) _ramHistory.removeAt(0)
        _ramHistory.add(snap.ramUsagePercent)

        snap.cpuFrequencyPercent?.let { frequency ->
            if (_cpuHistory.size >= HISTORY_MAX_POINTS) _cpuHistory.removeAt(0)
            _cpuHistory.add(frequency)
        }

        val nowMs = clockMs()
        if (nowMs - lastListRefreshMs >= APP_LIST_REFRESH_INTERVAL_MS && !isBusy) {
            lastListRefreshMs = nowMs
            refreshRecentApps()
        }

        // Auto-optimización; la política evita pedir cierres en bucle (histéresis y espera creciente)
        val threshold = currentSettings.autoOptimizeThresholdPercent
        if (canCloseOtherApps &&
            currentSettings.autoOptimizeEnabled &&
            !isBusy &&
            autoOptimizePolicy.shouldTrim(snap.ramUsagePercent, threshold, nowMs)
        ) {
            addLog(
                String.format(
                    Locale.US,
                    "[Auto-Optimización] Uso de RAM alto (%.1f%% >= %d%%). Liberando procesos en 2º plano...",
                    snap.ramUsagePercent,
                    threshold
                )
            )
            releaseRamNow()

            // releaseRamNow deja en snapshot la lectura tomada después de la solicitud
            val ramAfter = snapshot.ramUsagePercent
            val waitIncreased = autoOptimizePolicy.recordTrim(ramAfter, threshold, nowMs)
            val rearmBelow = threshold - AutoOptimizePolicy.REARM_MARGIN_PERCENT
            if (ramAfter >= rearmBelow) {
                addLog(
                    String.format(
                        Locale.US,
                        "[Auto-Optimización] La RAM sigue en %.1f%%: no se volverá a pedir el cierre hasta que baje del %.0f%%.",
                        ramAfter,
                        rearmBelow
                    )
                )
            }
            if (waitIncreased) {
                addLog(
                    "[Auto-Optimización] La solicitud no bajó la RAM de forma duradera: la espera mínima sube a " +
                        "${autoOptimizePolicy.cooldownMs / 60_000L} min."
                )
            }
        }
    }

    /** Al volver a la app: el permiso de Acceso a Uso pudo cambiar en Ajustes. */
    fun onResume() {
        val updatedAccess = monitor.hasUsageStatsPermission()
        if (updatedAccess != hasUsageAccess) {
            hasUsageAccess = updatedAccess
            addLog(
                if (updatedAccess) {
                    "Permiso de Acceso a Uso concedido: lista de apps usadas recientemente activada."
                } else {
                    "Permiso de Acceso a Uso desactivado: la lista de apps usadas recientemente queda vacía."
                }
            )
        }
        viewModelScope.launch { refreshRecentApps() }
    }

    fun refreshRecentAppsFromUser() {
        viewModelScope.launch {
            refreshRecentApps()
            addLog("Lista de apps usadas recientemente actualizada.")
        }
    }

    private suspend fun refreshRecentApps() {
        hasUsageAccess = monitor.hasUsageStatsPermission()
        val list = withContext(ioDispatcher) { monitor.getRecentlyUsedApps(12) }
        _recentApps.clear()
        _recentApps.addAll(list)
    }

    // =========================================================================
    // ACCIONES DE RAM Y CACHÉ
    // =========================================================================

    /** Ejecuta [block] marcando la pantalla como ocupada; no hace nada si ya hay otra acción en curso. */
    private fun launchExclusive(block: suspend () -> Unit) {
        if (isBusy) return
        isBusy = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                isBusy = false
            }
        }
    }

    fun releaseRam() {
        if (isBusy) return
        viewModelScope.launch { releaseRamNow() }
    }

    private suspend fun releaseRamNow() {
        if (isBusy) return
        isBusy = true
        try {
            val result = optimizer.releaseRamWorkingSetsAsync()
            sessionFreedRamMb += result.freedRamMb
            lastActionBannerText = "✅ ${result.summaryMessage}"
            addLog(result.summaryMessage)
            snapshot = monitor.getMetricsSnapshotAsync()
            refreshRecentApps()
        } finally {
            isBusy = false
        }
    }

    /**
     * 1-Clic en Android 13 o anterior: solicitud de cierre, purga de apps en caché (si está activada) y
     * limpieza de la caché de la app. En Android 14+ la pantalla abre el gestor de almacenamiento.
     */
    fun oneClickOptimize() = launchExclusive {
        addLog("=== Iniciando Optimización Integral 1-Clic ===")

        val ramRes = optimizer.releaseRamWorkingSetsAsync()
        var totalRamGain = ramRes.freedRamMb
        addLog(ramRes.summaryMessage)

        if (currentSettings.purgeCachedAppsOnOneClick) {
            val standbyRes = optimizer.purgeRamStandbyCacheAsync()
            totalRamGain += standbyRes.freedRamMb
            addLog(standbyRes.summaryMessage)
        }
        sessionFreedRamMb += totalRamGain

        val diskRes = optimizer.cleanAppCacheAsync()
        sessionCleanedCacheMb += diskRes.freedDiskMb
        addLog(diskRes.summaryMessage)

        snapshot = monitor.getMetricsSnapshotAsync()
        refreshRecentApps()

        val postScan = optimizer.scanAppCacheAsync()
        diskCacheSizeText = String.format(Locale.US, "%.2f MB", postScan.totalSizeMb)

        lastActionBannerText = String.format(
            Locale.US,
            "✅ Optimización completada: memoria disponible +%.1f MB y %.2f MB de caché de la app eliminados.",
            totalRamGain,
            diskRes.freedDiskMb
        )
        addLog("=== Optimización Integral 1-Clic finalizada con éxito ===")
    }

    fun purgeCachedApps() = launchExclusive {
        val res = optimizer.purgeRamStandbyCacheAsync()
        sessionFreedRamMb += res.freedRamMb
        lastActionBannerText = "✅ ${res.summaryMessage}"
        addLog(res.summaryMessage)
        snapshot = monitor.getMetricsSnapshotAsync()
        refreshRecentApps()
    }

    fun scanAppCache() = launchExclusive {
        diskCacheSizeText = "Escaneando..."
        val scan = optimizer.scanAppCacheAsync()
        diskCacheSizeText = String.format(Locale.US, "%.2f MB", scan.totalSizeMb)
        lastActionBannerText = "🔍 ${scan.detailsMessage}"
        addLog(scan.detailsMessage)
    }

    fun cleanAppCache() = launchExclusive {
        val clean = optimizer.cleanAppCacheAsync()
        sessionCleanedCacheMb += clean.freedDiskMb
        lastActionBannerText = "✅ ${clean.summaryMessage}"
        addLog(clean.summaryMessage)

        val scanAfter = optimizer.scanAppCacheAsync()
        diskCacheSizeText = String.format(Locale.US, "%.2f MB", scanAfter.totalSizeMb)
    }

    fun trimApp(item: RecentAppItem) {
        viewModelScope.launch {
            val (ok, freedMb, msg) = optimizer.trimSingleProcess(item.packageName, item.appName)
            if (ok && freedMb > 0) {
                sessionFreedRamMb += freedMb
            }
            lastActionBannerText = if (ok) "✅ $msg" else "ℹ️ $msg"
            addLog(msg)
            snapshot = monitor.getMetricsSnapshotAsync()
            refreshRecentApps()
        }
    }

    // =========================================================================
    // AJUSTES
    // =========================================================================

    fun selectTheme(themeId: String) {
        val newTheme = settingsStore.getThemeById(themeId)
        activeTheme = newTheme
        applySettings(currentSettings.copy(themeId = newTheme.id))
    }

    fun updateSettings(updated: AppSettingsData, logMessage: String?) {
        applySettings(updated)
        if (logMessage != null) {
            addLog(logMessage)
        }
    }

    fun toggleAutoOptimize() {
        val next = !currentSettings.autoOptimizeEnabled
        applySettings(currentSettings.copy(autoOptimizeEnabled = next))
        addLog(
            if (next) {
                "[Configuración] Auto-optimización de RAM activada (>${currentSettings.autoOptimizeThresholdPercent}%)."
            } else {
                "[Configuración] Auto-optimización de RAM desactivada."
            }
        )
    }

    fun resetDefaults() {
        val wasAutoEnabled = currentSettings.autoOptimizeEnabled
        val defaults = settingsStore.resetToDefaults()
        currentSettings = defaults
        activeTheme = settingsStore.getThemeById(defaults.themeId)
        if (defaults.autoOptimizeEnabled && !wasAutoEnabled) {
            autoOptimizePolicy.reset()
        }
        addLog("[Configuración] Se han restaurado los ajustes predeterminados.")
    }

    private fun applySettings(updated: AppSettingsData) {
        val wasAutoEnabled = currentSettings.autoOptimizeEnabled
        settingsStore.saveSettings(updated)
        currentSettings = settingsStore.current

        // Al activar Auto-RAM se parte de cero (sin esperas acumuladas)
        if (currentSettings.autoOptimizeEnabled && !wasAutoEnabled) {
            autoOptimizePolicy.reset()
        }
    }
}
