package com.sylveroptimizer.android.ui

import android.content.Intent
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import com.sylveroptimizer.android.services.AppSettingsService
import com.sylveroptimizer.android.services.AutoOptimizePolicy
import com.sylveroptimizer.android.services.ColorThemeDefinition
import com.sylveroptimizer.android.services.OptimizerService
import com.sylveroptimizer.android.services.RecentAppItem
import com.sylveroptimizer.android.services.SystemMetricsSnapshot
import com.sylveroptimizer.android.services.SystemMonitorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val HISTORY_MAX_POINTS = 60

/** Cada cuánto se refresca la lista de apps desde el ciclo de telemetría. */
private const val APP_LIST_REFRESH_INTERVAL_MS = 30_000L

/** Tiempo desde el último uso de una app: "ahora", "hace 5 min" o "hace 3 h". */
private fun formatLastUsed(lastUsedMs: Long): String {
    val minutes = ((System.currentTimeMillis() - lastUsedMs) / 60_000L).coerceAtLeast(0L)
    return when {
        minutes < 1L -> "ahora"
        minutes < 60L -> "hace $minutes min"
        else -> "hace ${minutes / 60L} h"
    }
}

/** "N/D" si el sistema no informa la temperatura de la batería. */
private fun formatBatteryTemperature(celsius: Double?): String {
    return celsius?.let { String.format(Locale.US, "%.1f °C", it) } ?: "N/D"
}

@Composable
fun SylverOptimizerScreen(
    lifecycle: Lifecycle,
    settingsService: AppSettingsService,
    monitorService: SystemMonitorService,
    optimizerService: OptimizerService,
    onThemeChanged: (ColorThemeDefinition) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Android 14+ no permite cerrar procesos de otras apps: esas acciones se ocultan
    val canCloseOtherApps = optimizerService.canCloseOtherApps

    var currentSettings by remember { mutableStateOf(settingsService.current) }
    var activeTheme by remember { mutableStateOf(settingsService.getThemeById(currentSettings.themeId)) }
    var showSettingsView by remember { mutableStateOf(false) }
    var showCpuInfoDialog by remember { mutableStateOf(false) }

    // Primera lectura real y síncrona, para no mostrar valores inventados al abrir la app
    var snapshot by remember { mutableStateOf(monitorService.getMetricsSnapshot()) }
    val ramHistory = remember { mutableStateListOf<Double>().apply { repeat(HISTORY_MAX_POINTS) { add(0.0) } } }
    val cpuHistory = remember { mutableStateListOf<Double>().apply { repeat(HISTORY_MAX_POINTS) { add(0.0) } } }
    val activityLog = remember { mutableStateListOf<String>() }
    val topProcesses = remember { mutableStateListOf<RecentAppItem>() }

    var sessionFreedRamMb by remember { mutableDoubleStateOf(0.0) }
    var sessionCleanedCacheMb by remember { mutableDoubleStateOf(0.0) }
    var diskCacheSizeText by remember { mutableStateOf("Calculando...") }
    var lastActionBannerText by remember {
        mutableStateOf(
            if (canCloseOtherApps) {
                "Listo para liberar memoria RAM en 2º plano, purgar apps en espera y limpiar la caché de la app."
            } else {
                "Listo para monitorear la memoria y la CPU. Para liberar espacio, usa el gestor de almacenamiento de Android."
            }
        )
    }
    var isBusyOptimizing by remember { mutableStateOf(false) }
    var hasUsageAccess by remember { mutableStateOf(monitorService.hasUsageStatsPermission()) }
    val autoOptimizePolicy = remember { AutoOptimizePolicy() }

    fun addLog(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        activityLog.add(0, "[$time] $message")
        while (activityLog.size > 100) {
            activityLog.removeAt(activityLog.lastIndex)
        }
    }

    fun formatSessionCounter(mb: Double): String {
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    suspend fun refreshProcessesList() {
        hasUsageAccess = monitorService.hasUsageStatsPermission()
        val list = withContext(Dispatchers.IO) { monitorService.getRecentlyUsedApps(12) }
        topProcesses.clear()
        topProcesses.addAll(list)
    }

    // Gestor de almacenamiento del sistema: el único que puede liberar caché de otras apps
    fun openStorageManager() {
        val intents = listOf(
            Intent(StorageManager.ACTION_MANAGE_STORAGE),
            Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        )
        for (intent in intents) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                addLog("Abriendo el gestor de almacenamiento de Android.")
                return
            } catch (_: Exception) {
                // Algunos fabricantes no implementan ACTION_MANAGE_STORAGE: se prueba la siguiente
            }
        }
        addLog("No se pudo abrir el gestor de almacenamiento de Android.")
    }

    suspend fun executeReleaseRam() {
        if (isBusyOptimizing) return
        isBusyOptimizing = true
        try {
            val result = optimizerService.releaseRamWorkingSetsAsync()
            sessionFreedRamMb += result.freedRamMb
            lastActionBannerText = "✅ ${result.summaryMessage}"
            addLog(result.summaryMessage)
            snapshot = monitorService.getMetricsSnapshotAsync()
            refreshProcessesList()
        } finally {
            isBusyOptimizing = false
        }
    }

    // Actualizar permisos y lista al regresar a la aplicación (ON_RESUME)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val updatedAccess = monitorService.hasUsageStatsPermission()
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
                scope.launch { refreshProcessesList() }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Inicialización al arrancar la aplicación
    LaunchedEffect(Unit) {
        onThemeChanged(activeTheme)
        addLog("SylverOptimizer iniciado en Android. Monitoreando RAM (/proc/meminfo) y frecuencias de CPU.")
        if (hasUsageAccess) {
            addLog("Permiso de Acceso a Uso activo: lista de apps usadas recientemente habilitada.")
        } else {
            addLog("Sin permiso de Acceso a Uso: concédelo arriba a la derecha para ver las apps usadas recientemente.")
        }
        if (!canCloseOtherApps) {
            addLog("Android 14 o superior: liberar RAM de otras apps no está disponible; el sistema administra los procesos en 2º plano.")
        }
        if (!monitorService.cpuFrequencyReadable) {
            addLog("Este dispositivo no permite leer la frecuencia de la CPU (cpufreq en sysfs): se muestra N/D.")
        }
        refreshProcessesList()
        val initialScan = optimizerService.scanAppCacheAsync()
        diskCacheSizeText = String.format(Locale.US, "%.2f MB", initialScan.totalSizeMb)
    }

    // Al activar Auto-RAM se parte de cero (sin esperas acumuladas)
    LaunchedEffect(currentSettings.autoOptimizeEnabled) {
        if (currentSettings.autoOptimizeEnabled) {
            autoOptimizePolicy.reset()
        }
    }

    // Bucle de telemetría en tiempo real (en Dispatchers.IO y pausado automáticamente en segundo plano)
    LaunchedEffect(lifecycle, currentSettings.telemetryIntervalMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // La lista ya se carga al iniciar y en ON_RESUME: aquí solo se refresca cada tanto
            var lastListRefreshMs = System.currentTimeMillis()

            while (isActive) {
                val snap = monitorService.getMetricsSnapshotAsync()
                snapshot = snap

                if (ramHistory.size >= HISTORY_MAX_POINTS) ramHistory.removeAt(0)
                ramHistory.add(snap.ramUsagePercent)

                snap.cpuFrequencyPercent?.let { frequency ->
                    if (cpuHistory.size >= HISTORY_MAX_POINTS) cpuHistory.removeAt(0)
                    cpuHistory.add(frequency)
                }

                val nowMs = System.currentTimeMillis()
                if (nowMs - lastListRefreshMs >= APP_LIST_REFRESH_INTERVAL_MS && !isBusyOptimizing) {
                    lastListRefreshMs = nowMs
                    refreshProcessesList()
                }

                // Auto-optimización; la política evita pedir cierres en bucle (histéresis y espera creciente)
                val threshold = currentSettings.autoOptimizeThresholdPercent
                if (canCloseOtherApps &&
                    currentSettings.autoOptimizeEnabled &&
                    !isBusyOptimizing &&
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
                    executeReleaseRam()

                    // executeReleaseRam deja en snapshot la lectura tomada después de la solicitud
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

                delay(currentSettings.telemetryIntervalMs.toLong())
            }
        }
    }

    val logoGradient = Brush.linearGradient(
        colors = listOf(activeTheme.accentPrimary, activeTheme.accentSecondary)
    )
    val bannerGradient = Brush.horizontalGradient(
        colors = listOf(activeTheme.bannerGradStart, activeTheme.bannerGradMid, activeTheme.bannerGradEnd)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(activeTheme.windowBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        // ================================================================
        // BARRA SUPERIOR GLOBAL Y NAVEGACIÓN
        // ================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(logoGradient),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "⚡",
                            fontSize = 20.sp,
                            color = activeTheme.accentPrimaryButtonFg
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "SylverOptimizer",
                            color = activeTheme.textPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Optimizador de RAM, Caché y Monitor de CPU para Android",
                            color = activeTheme.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Botón de permiso de Acceso a Uso
                OutlinedButton(
                    onClick = {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        } catch (_: Exception) {
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        1.dp,
                        if (hasUsageAccess) activeTheme.accentPrimary else activeTheme.secondaryButtonBorder
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = activeTheme.secondaryButtonBg,
                        contentColor = if (hasUsageAccess) activeTheme.accentPrimary else activeTheme.textPrimary
                    )
                ) {
                    Text(
                        text = if (hasUsageAccess) "⚡ Uso Activo" else "🛡️ Acceso a Uso",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Fila de pestañas + Toggle rápido de Auto-optimización
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(activeTheme.cardBg)
                        .border(1.dp, activeTheme.cardBorder, RoundedCornerShape(8.dp))
                        .padding(3.dp)
                ) {
                    val dashBg = if (!showSettingsView) activeTheme.accentSecondaryBg else Color.Transparent
                    val dashFg = if (!showSettingsView) activeTheme.accentSecondaryFg else activeTheme.textPrimary
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(dashBg)
                            .clickable { showSettingsView = false }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "📊 Panel Principal",
                            color = dashFg,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    val setBg = if (showSettingsView) activeTheme.accentSecondaryBg else Color.Transparent
                    val setFg = if (showSettingsView) activeTheme.accentSecondaryFg else activeTheme.textPrimary
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(setBg)
                            .clickable { showSettingsView = true }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "⚙️ Configuración",
                            color = setFg,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Toggle rápido de Auto-liberar RAM (solo donde Android permite cerrar otras apps)
                if (canCloseOtherApps) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(activeTheme.cardBg)
                            .border(1.dp, activeTheme.cardBorder, RoundedCornerShape(8.dp))
                            .clickable {
                                val next = !currentSettings.autoOptimizeEnabled
                                val updated = currentSettings.copy(autoOptimizeEnabled = next)
                                settingsService.saveSettings(updated)
                                currentSettings = settingsService.current
                                addLog(
                                    if (next) {
                                        "[Configuración] Auto-optimización de RAM activada (>${currentSettings.autoOptimizeThresholdPercent}%)."
                                    } else {
                                        "[Configuración] Auto-optimización de RAM desactivada."
                                    }
                                )
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = currentSettings.autoOptimizeEnabled,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(
                                checkedColor = activeTheme.accentPrimary,
                                uncheckedColor = activeTheme.textSecondary,
                                checkmarkColor = activeTheme.accentPrimaryButtonFg
                            ),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Auto-RAM (>${currentSettings.autoOptimizeThresholdPercent}%)",
                            color = activeTheme.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // ================================================================
        // CONTENIDO PRINCIPAL: PANEL DE MONITOREO vs CONFIGURACIÓN
        // ================================================================
        if (!showSettingsView) {
            DashboardContent(
                snapshot = snapshot,
                ramHistory = ramHistory,
                cpuHistory = cpuHistory,
                topProcesses = topProcesses,
                activityLog = activityLog,
                sessionFreedRamText = formatSessionCounter(sessionFreedRamMb),
                sessionCleanedCacheText = formatSessionCounter(sessionCleanedCacheMb),
                diskCacheSizeText = diskCacheSizeText,
                lastActionBannerText = lastActionBannerText,
                isBusyOptimizing = isBusyOptimizing,
                canCloseOtherApps = canCloseOtherApps,
                hasUsageAccess = hasUsageAccess,
                cpuFrequencyReadable = monitorService.cpuFrequencyReadable,
                logicalCores = monitorService.logicalCores,
                theme = activeTheme,
                bannerGradient = bannerGradient,
                onShowCpuInfo = { showCpuInfoDialog = true },
                onOneClickOptimize = {
                    if (isBusyOptimizing) return@DashboardContent
                    if (!canCloseOtherApps) {
                        openStorageManager()
                        return@DashboardContent
                    }
                    scope.launch {
                        isBusyOptimizing = true
                        try {
                            addLog("=== Iniciando Optimización Integral 1-Clic ===")

                            val ramRes = optimizerService.releaseRamWorkingSetsAsync()
                            var totalRamGain = ramRes.freedRamMb
                            addLog(ramRes.summaryMessage)

                            if (currentSettings.purgeCachedAppsOnOneClick) {
                                val standbyRes = optimizerService.purgeRamStandbyCacheAsync()
                                totalRamGain += standbyRes.freedRamMb
                                addLog(standbyRes.summaryMessage)
                            }
                            sessionFreedRamMb += totalRamGain

                            val diskRes = optimizerService.cleanAppCacheAsync()
                            sessionCleanedCacheMb += diskRes.freedDiskMb
                            addLog(diskRes.summaryMessage)

                            snapshot = monitorService.getMetricsSnapshotAsync()
                            refreshProcessesList()

                            val postScan = optimizerService.scanAppCacheAsync()
                            diskCacheSizeText = String.format(Locale.US, "%.2f MB", postScan.totalSizeMb)

                            lastActionBannerText = String.format(
                                Locale.US,
                                "✅ Optimización completada: memoria disponible +%.1f MB y %.2f MB de caché de la app eliminados.",
                                totalRamGain,
                                diskRes.freedDiskMb
                            )
                            addLog("=== Optimización Integral 1-Clic finalizada con éxito ===")
                        } finally {
                            isBusyOptimizing = false
                        }
                    }
                },
                onReleaseRam = {
                    scope.launch { executeReleaseRam() }
                },
                onPurgeStandby = {
                    if (isBusyOptimizing) return@DashboardContent
                    scope.launch {
                        isBusyOptimizing = true
                        try {
                            val res = optimizerService.purgeRamStandbyCacheAsync()
                            sessionFreedRamMb += res.freedRamMb
                            lastActionBannerText = "✅ ${res.summaryMessage}"
                            addLog(res.summaryMessage)
                            snapshot = monitorService.getMetricsSnapshotAsync()
                            refreshProcessesList()
                        } finally {
                            isBusyOptimizing = false
                        }
                    }
                },
                onScanDiskCache = {
                    if (isBusyOptimizing) return@DashboardContent
                    scope.launch {
                        isBusyOptimizing = true
                        try {
                            diskCacheSizeText = "Escaneando..."
                            val scan = optimizerService.scanAppCacheAsync()
                            diskCacheSizeText = String.format(Locale.US, "%.2f MB", scan.totalSizeMb)
                            lastActionBannerText = "🔍 ${scan.detailsMessage}"
                            addLog(scan.detailsMessage)
                        } finally {
                            isBusyOptimizing = false
                        }
                    }
                },
                onCleanDiskCache = {
                    if (isBusyOptimizing) return@DashboardContent
                    scope.launch {
                        isBusyOptimizing = true
                        try {
                            val clean = optimizerService.cleanAppCacheAsync()
                            sessionCleanedCacheMb += clean.freedDiskMb
                            lastActionBannerText = "✅ ${clean.summaryMessage}"
                            addLog(clean.summaryMessage)

                            val scanAfter = optimizerService.scanAppCacheAsync()
                            diskCacheSizeText = String.format(Locale.US, "%.2f MB", scanAfter.totalSizeMb)
                        } finally {
                            isBusyOptimizing = false
                        }
                    }
                },
                onOpenStorageManager = { openStorageManager() },
                onTrimSingleProcess = { item ->
                    scope.launch {
                        val (ok, freedMb, msg) = optimizerService.trimSingleProcess(item.packageName, item.appName)
                        if (ok && freedMb > 0) {
                            sessionFreedRamMb += freedMb
                        }
                        lastActionBannerText = if (ok) "✅ $msg" else "ℹ️ $msg"
                        addLog(msg)
                        snapshot = monitorService.getMetricsSnapshotAsync()
                        refreshProcessesList()
                    }
                },
                onOpenAppSettings = { item ->
                    // La lista se refresca en ON_RESUME: si el usuario fuerza la detención, la app sale de ella
                    try {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", item.packageName, null)
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                        addLog("Abriendo Ajustes de '${item.appName}' para forzar su detención.")
                    } catch (_: Exception) {
                        addLog("No se pudieron abrir los Ajustes de '${item.appName}'.")
                    }
                },
                onRefreshProcesses = {
                    scope.launch {
                        refreshProcessesList()
                        addLog("Lista de apps usadas recientemente actualizada.")
                    }
                },
                onClearLog = {
                    activityLog.clear()
                    addLog("Registro de eventos limpiado.")
                }
            )
        } else {
            SettingsContent(
                themes = settingsService.themes,
                activeTheme = activeTheme,
                currentSettings = currentSettings,
                canCloseOtherApps = canCloseOtherApps,
                bannerGradient = bannerGradient,
                onSelectTheme = { themeId ->
                    val newTheme = settingsService.getThemeById(themeId)
                    activeTheme = newTheme
                    val updated = currentSettings.copy(themeId = newTheme.id)
                    settingsService.saveSettings(updated)
                    currentSettings = settingsService.current
                    onThemeChanged(newTheme)
                },
                onUpdateSettings = { updated, logMessage ->
                    settingsService.saveSettings(updated)
                    currentSettings = settingsService.current
                    if (logMessage != null) {
                        addLog(logMessage)
                    }
                },
                onResetDefaults = {
                    val defaults = settingsService.resetToDefaults()
                    currentSettings = defaults
                    val defTheme = settingsService.getThemeById(defaults.themeId)
                    activeTheme = defTheme
                    onThemeChanged(defTheme)
                    addLog("[Configuración] Se han restaurado los ajustes predeterminados.")
                },
                onBackToDashboard = { showSettingsView = false }
            )
        }
    }

    if (showCpuInfoDialog) {
        AlertDialog(
            onDismissRequest = { showCpuInfoDialog = false },
            containerColor = activeTheme.cardBg,
            titleContentColor = activeTheme.textPrimary,
            textContentColor = activeTheme.textSecondary,
            title = {
                Text(
                    text = "📱 INFORMACIÓN DEL PROCESADOR / SoC",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(
                        text = monitorService.cpuModelName,
                        color = activeTheme.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${monitorService.logicalCores} Núcleos Lógicos • Arquitectura ${monitorService.deviceArchitecture}",
                        color = activeTheme.accentSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Temperatura de la batería: " + formatBatteryTemperature(snapshot.batteryTempCelsius),
                        color = activeTheme.textSecondary,
                        fontSize = 12.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showCpuInfoDialog = false }) {
                    Text(
                        text = "Cerrar",
                        color = activeTheme.accentPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        )
    }
}

@Composable
private fun DashboardContent(
    snapshot: SystemMetricsSnapshot,
    ramHistory: List<Double>,
    cpuHistory: List<Double>,
    topProcesses: List<RecentAppItem>,
    activityLog: List<String>,
    sessionFreedRamText: String,
    sessionCleanedCacheText: String,
    diskCacheSizeText: String,
    lastActionBannerText: String,
    isBusyOptimizing: Boolean,
    canCloseOtherApps: Boolean,
    hasUsageAccess: Boolean,
    cpuFrequencyReadable: Boolean,
    logicalCores: Int,
    theme: ColorThemeDefinition,
    bannerGradient: Brush,
    onShowCpuInfo: () -> Unit,
    onOneClickOptimize: () -> Unit,
    onReleaseRam: () -> Unit,
    onPurgeStandby: () -> Unit,
    onScanDiskCache: () -> Unit,
    onCleanDiskCache: () -> Unit,
    onOpenStorageManager: () -> Unit,
    onTrimSingleProcess: (RecentAppItem) -> Unit,
    onOpenAppSettings: (RecentAppItem) -> Unit,
    onRefreshProcesses: () -> Unit,
    onClearLog: () -> Unit
) {
    val scrollState = rememberScrollState()

    // "—" si una lectura falla en un dispositivo legible; "N/D" si el dispositivo no deja leer cpufreq
    val cpuFrequencyText = snapshot.cpuFrequencyPercent?.let { String.format(Locale.US, "%.0f%%", it) }
        ?: if (cpuFrequencyReadable) "—" else "N/D"

    // El estado se basa solo en la RAM: una frecuencia alta no equivale a carga alta
    val (healthDotColor, healthTitle) = when {
        snapshot.ramUsagePercent >= 85.0 ->
            ColorCriticalRed to String.format(
                Locale.US,
                "Estado del Sistema: Carga Elevada (RAM %.0f%% • Frec. CPU %s)",
                snapshot.ramUsagePercent,
                cpuFrequencyText
            )
        snapshot.ramUsagePercent >= 68.0 ->
            ColorWarningAmber to String.format(
                Locale.US,
                "Estado del Sistema: Carga Moderada (RAM %.0f%% • Frec. CPU %s)",
                snapshot.ramUsagePercent,
                cpuFrequencyText
            )
        else ->
            theme.accentPrimary to String.format(
                Locale.US,
                "Estado del Sistema: Rendimiento Óptimo (RAM %.0f%% • Frec. CPU %s)",
                snapshot.ramUsagePercent,
                cpuFrequencyText
            )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ================================================================
        // 1. BANNER DE OPTIMIZACIÓN RÁPIDA (1-CLIC)
        // ================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bannerGradient)
                .border(1.dp, theme.bannerBorder, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(healthDotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = healthTitle,
                    color = theme.textPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = lastActionBannerText,
                color = theme.textSecondary,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.subCardBg)
                        .border(1.dp, theme.subCardBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "RAM LIBERADA (SESIÓN)",
                        color = theme.textSecondary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = sessionFreedRamText,
                        color = theme.accentPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.subCardBg)
                        .border(1.dp, theme.subCardBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "CACHÉ LIMPIADA (SESIÓN)",
                        color = theme.textSecondary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = sessionCleanedCacheText,
                        color = theme.accentSecondary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Button(
                onClick = onOneClickOptimize,
                enabled = !isBusyOptimizing,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = theme.accentPrimaryButtonBg,
                    contentColor = theme.accentPrimaryButtonFg
                ),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                Text(
                    // En Android 14+ la acción útil es el gestor de almacenamiento del sistema
                    text = when {
                        !canCloseOtherApps -> "📦 LIBERAR ESPACIO (ANDROID)"
                        isBusyOptimizing -> "⏳ OPTIMIZANDO SISTEMA..."
                        else -> "🚀 OPTIMIZAR TODO (1-CLIC)"
                    },
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // ================================================================
        // 2. TARJETA DE MEMORIA RAM FÍSICA & CACHÉ
        // ================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(theme.cardBg)
                .border(1.dp, theme.cardBorder, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MEMORIA RAM FÍSICA & CACHÉ",
                    color = theme.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = String.format(Locale.US, "%.1f GB Totales", snapshot.totalRamGb),
                    color = theme.accentPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularMetricGauge(
                    percent = snapshot.ramUsagePercent,
                    primaryText = String.format(Locale.US, "%.0f%%", snapshot.ramUsagePercent),
                    secondaryText = String.format(
                        Locale.US,
                        "%.1f / %.1f GB",
                        snapshot.usedRamGb,
                        snapshot.totalRamGb
                    ),
                    arcColor = resolveLoadColor(snapshot.ramUsagePercent, theme = theme),
                    trackColor = theme.subCardBorder,
                    textPrimary = theme.textPrimary,
                    textSecondary = theme.textSecondary
                )

                Spacer(modifier = Modifier.width(12.dp))

                RealTimeAreaChart(
                    title = "Historial RAM (60s)",
                    values = ramHistory,
                    lineColor = theme.accentPrimary,
                    areaColor = theme.accentPrimary.copy(alpha = 0.18f),
                    subCardBg = theme.subCardBg,
                    subCardBorder = theme.subCardBorder,
                    textMuted = theme.textMuted,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MetricDetailTile(
                    label = "En Uso",
                    value = String.format(Locale.US, "%.2f GB", snapshot.usedRamGb),
                    valueColor = theme.textPrimary,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
                MetricDetailTile(
                    label = "Disponible",
                    value = String.format(Locale.US, "%.2f GB", snapshot.availableRamGb),
                    valueColor = theme.accentPrimary,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
                MetricDetailTile(
                    label = "Caché Kernel",
                    value = String.format(Locale.US, "%.2f GB", snapshot.systemCacheGb),
                    valueColor = theme.accentSecondary,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
                MetricDetailTile(
                    label = "Swap / ZRAM",
                    value = String.format(
                        Locale.US,
                        "%.1f / %.1f GB",
                        snapshot.swapUsedGb,
                        snapshot.swapTotalGb
                    ),
                    valueColor = theme.accentTertiary,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (canCloseOtherApps) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onReleaseRam,
                        enabled = !isBusyOptimizing,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, theme.accentSecondaryBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = theme.accentSecondaryBg,
                            contentColor = theme.accentSecondaryFg
                        )
                    ) {
                        Text(
                            text = "🧹 Liberar RAM (2º Plano)",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onPurgeStandby,
                        enabled = !isBusyOptimizing,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, theme.secondaryButtonBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = theme.secondaryButtonBg,
                            contentColor = theme.textPrimary
                        )
                    ) {
                        Text(
                            text = "⚡ Purgar Caché RAM",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Cerrar apps en 2º plano las obliga a arrancar desde cero la próxima vez: " +
                        "suele gastar más CPU y batería que dejar que Android las administre.",
                    color = theme.textMuted,
                    fontSize = 10.5.sp
                )
            } else {
                Text(
                    text = "Android 14 o superior no permite que una app cierre procesos de otras apps: " +
                        "el sistema libera la RAM cuando la necesita. Para cerrar una app, usa 'Ajustes' " +
                        "en la lista de apps.",
                    color = theme.textMuted,
                    fontSize = 11.sp
                )
            }
        }

        // ================================================================
        // 3. TARJETA DE CPU / SoC & CACHÉ DEL SISTEMA
        // ================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(theme.cardBg)
                .border(1.dp, theme.cardBorder, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "PROCESADOR (CPU / SoC) & CACHÉ DE LA APP",
                    color = theme.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )

                Box(
                    modifier = Modifier
                        .size(width = 26.dp, height = 22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(theme.accentSecondaryBg)
                        .border(1.dp, theme.accentSecondaryBorder, RoundedCornerShape(6.dp))
                        .clickable { onShowCpuInfo() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "ⓘ",
                        color = theme.accentSecondaryFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Frecuencia media respecto a la máxima, no uso de CPU: sin umbrales de alerta
                CircularMetricGauge(
                    percent = snapshot.cpuFrequencyPercent ?: 0.0,
                    primaryText = cpuFrequencyText,
                    secondaryText = "de frec. máx.",
                    arcColor = theme.accentSecondary,
                    trackColor = theme.subCardBorder,
                    textPrimary = theme.textPrimary,
                    textSecondary = theme.textSecondary
                )

                Spacer(modifier = Modifier.width(12.dp))

                RealTimeAreaChart(
                    title = "Frecuencia media CPU (60s)",
                    values = cpuHistory,
                    lineColor = theme.accentSecondary,
                    areaColor = theme.accentSecondary.copy(alpha = 0.18f),
                    subCardBg = theme.subCardBg,
                    subCardBorder = theme.subCardBorder,
                    textMuted = theme.textMuted,
                    modifier = Modifier.weight(1f),
                    unavailableText = if (cpuFrequencyReadable) null else "No disponible en este dispositivo"
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MetricDetailTile(
                    label = "Núcleos",
                    value = logicalCores.toString(),
                    valueColor = theme.accentSecondary,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
                MetricDetailTile(
                    label = "Temp. Batería",
                    value = formatBatteryTemperature(snapshot.batteryTempCelsius),
                    valueColor = theme.textPrimary,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
                MetricDetailTile(
                    label = "Caché App",
                    value = diskCacheSizeText,
                    valueColor = ColorWarningAmber,
                    theme = theme,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onScanDiskCache,
                    enabled = !isBusyOptimizing,
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, theme.secondaryButtonBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = theme.secondaryButtonBg,
                        contentColor = theme.textPrimary
                    )
                ) {
                    Text(
                        text = "🔍 Analizar",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                OutlinedButton(
                    onClick = onCleanDiskCache,
                    enabled = !isBusyOptimizing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, theme.accentSecondaryBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = theme.accentSecondaryBg,
                        contentColor = theme.accentSecondaryFg
                    )
                ) {
                    Text(
                        text = "🗑️ Limpiar caché de la app",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Android no permite que una app borre la caché de otras apps. " +
                    "Para liberar espacio en todo el teléfono, usa el gestor de almacenamiento de Android.",
                color = theme.textMuted,
                fontSize = 10.5.sp
            )

            // En Android 14+ el botón principal ya abre el gestor de almacenamiento
            if (canCloseOtherApps) {
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onOpenStorageManager,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, theme.secondaryButtonBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = theme.secondaryButtonBg,
                        contentColor = theme.textPrimary
                    )
                ) {
                    Text(
                        text = "📦 Liberar espacio (Ajustes de Android)",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // ================================================================
        // 4. TOP APLICACIONES CON MAYOR IMPACTO EN RAM
        // ================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(theme.cardBg)
                .border(1.dp, theme.cardBorder, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "APPS USADAS RECIENTEMENTE (${SystemMonitorService.RECENT_WINDOW_HOURS} h)",
                        color = theme.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (canCloseOtherApps) {
                            "Toca 'Liberar' para pedir el cierre de los procesos en 2º plano de una app"
                        } else {
                            "Toca 'Ajustes' para abrir la app en los Ajustes del sistema y forzar su detención"
                        },
                        color = theme.textMuted,
                        fontSize = 10.5.sp
                    )
                }

                OutlinedButton(
                    onClick = onRefreshProcesses,
                    enabled = !isBusyOptimizing,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, theme.secondaryButtonBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = theme.secondaryButtonBg,
                        contentColor = theme.textPrimary
                    )
                ) {
                    Text(
                        text = "🔄 Actualizar",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (topProcesses.isEmpty()) {
                Text(
                    text = if (hasUsageAccess) {
                        "No se usaron otras apps en las últimas ${SystemMonitorService.RECENT_WINDOW_HOURS} h."
                    } else {
                        "Concede 'Acceso a Uso' (botón de arriba a la derecha) para ver las apps usadas " +
                            "recientemente. Android no permite ver cuánta RAM usa cada app."
                    },
                    color = theme.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    topProcesses.forEach { proc ->
                        key(proc.packageName) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 68.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(theme.subCardBg)
                                    .border(1.dp, theme.subCardBorder, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = proc.appName,
                                        color = theme.textPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = proc.packageName,
                                        color = theme.textMuted,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                Text(
                                    text = formatLastUsed(proc.lastUsedMs),
                                    color = theme.accentPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )

                                Spacer(modifier = Modifier.width(12.dp))

                                OutlinedButton(
                                    onClick = {
                                        if (canCloseOtherApps) {
                                            onTrimSingleProcess(proc)
                                        } else {
                                            onOpenAppSettings(proc)
                                        }
                                    },
                                    enabled = !isBusyOptimizing,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .widthIn(min = 88.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, theme.secondaryButtonBorder),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = theme.secondaryButtonBg,
                                        contentColor = theme.textPrimary
                                    )
                                ) {
                                    Text(
                                        text = if (canCloseOtherApps) "Liberar" else "Ajustes",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ================================================================
        // 5. REGISTRO DE OPTIMIZACIÓN Y EVENTOS (LOG EN VIVO)
        // ================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(theme.cardBg)
                .border(1.dp, theme.cardBorder, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "REGISTRO DE OPTIMIZACIÓN Y EVENTOS",
                    color = theme.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                OutlinedButton(
                    onClick = onClearLog,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, theme.secondaryButtonBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = theme.secondaryButtonBg,
                        contentColor = theme.textPrimary
                    )
                ) {
                    Text(
                        text = "Limpiar Log",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.logBg)
                    .border(1.dp, theme.subCardBorder, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                activityLog.take(16).forEach { entry ->
                    Text(
                        text = entry,
                        color = theme.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun SettingsContent(
    themes: List<ColorThemeDefinition>,
    activeTheme: ColorThemeDefinition,
    currentSettings: com.sylveroptimizer.android.services.AppSettingsData,
    canCloseOtherApps: Boolean,
    bannerGradient: Brush,
    onSelectTheme: (String) -> Unit,
    onUpdateSettings: (com.sylveroptimizer.android.services.AppSettingsData, String?) -> Unit,
    onResetDefaults: () -> Unit,
    onBackToDashboard: () -> Unit
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Banner de Configuración
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bannerGradient)
                .border(1.dp, activeTheme.bannerBorder, RoundedCornerShape(12.dp))
                .padding(16.dp)
        ) {
            Text(
                text = "⚙️ Configuración de SylverOptimizer",
                color = activeTheme.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Elige entre los 8 temas de color en tiempo real y personaliza el comportamiento del optimizador. Los cambios se guardan automáticamente.",
                color = activeTheme.textSecondary,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onResetDefaults,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, activeTheme.secondaryButtonBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = activeTheme.secondaryButtonBg,
                        contentColor = activeTheme.textPrimary
                    )
                ) {
                    Text(
                        text = "🔄 Restaurar",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Button(
                    onClick = onBackToDashboard,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = activeTheme.accentPrimaryButtonBg,
                        contentColor = activeTheme.accentPrimaryButtonFg
                    )
                ) {
                    Text(
                        text = "← Volver al Panel",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Tarjeta de Selector de 8 Temas de Color
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(activeTheme.cardBg)
                .border(1.dp, activeTheme.cardBorder, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "🎨 TEMAS DE COLOR Y APARIENCIA VISUAL",
                        color = activeTheme.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Toca cualquier paleta para cambiar el aspecto visual al instante.",
                        color = activeTheme.textMuted,
                        fontSize = 11.sp
                    )
                }
                Text(
                    text = "Activo: ${activeTheme.name}",
                    color = activeTheme.accentPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Cuadrícula de 2 columnas para los 8 temas en pantallas móviles
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                themes.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        pair.forEach { item ->
                            ThemePreviewCard(
                                themeItem = item,
                                isSelected = item.id.equals(activeTheme.id, ignoreCase = true),
                                onSelect = { onSelectTheme(item.id) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // Automatización y Optimización de RAM (solo donde Android permite cerrar otras apps)
        if (canCloseOtherApps) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(activeTheme.cardBg)
                    .border(1.dp, activeTheme.cardBorder, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "🧠 AUTOMATIZACIÓN Y OPTIMIZACIÓN DE RAM",
                    color = activeTheme.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )

                // Auto-optimizar RAM
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(activeTheme.subCardBg)
                        .border(1.dp, activeTheme.subCardBorder, RoundedCornerShape(8.dp))
                        .clickable {
                            val next = !currentSettings.autoOptimizeEnabled
                            onUpdateSettings(
                                currentSettings.copy(autoOptimizeEnabled = next),
                                if (next) {
                                    "[Configuración] Auto-optimización de RAM activada (>${currentSettings.autoOptimizeThresholdPercent}%)."
                                } else {
                                    "[Configuración] Auto-optimización de RAM desactivada."
                                }
                            )
                        }
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = currentSettings.autoOptimizeEnabled,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(
                                checkedColor = activeTheme.accentPrimary,
                                uncheckedColor = activeTheme.textSecondary,
                                checkmarkColor = activeTheme.accentPrimaryButtonFg
                            ),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Liberar RAM automáticamente cuando supere el umbral",
                            color = activeTheme.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Pide el cierre de procesos en segundo plano cuando la RAM supera el umbral. Tras cada " +
                            "solicitud espera a que la RAM baje 5 puntos del umbral y, si no sirve, alarga la espera " +
                            "(de 60 s hasta 30 min). Cerrar apps las obliga a arrancar desde cero, lo que suele gastar " +
                            "más CPU y batería.",
                        color = activeTheme.textSecondary,
                        fontSize = 11.5.sp
                    )
                }

                // Slider de Umbral
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(activeTheme.subCardBg)
                        .border(1.dp, activeTheme.subCardBorder, RoundedCornerShape(8.dp))
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Umbral de disparo de uso de RAM:",
                            color = activeTheme.textPrimary,
                            fontSize = 12.5.sp
                        )
                        Text(
                            text = "${currentSettings.autoOptimizeThresholdPercent}%",
                            color = activeTheme.accentPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Slider(
                        value = currentSettings.autoOptimizeThresholdPercent.toFloat(),
                        onValueChange = { raw ->
                            val stepped = ((raw / 5f).roundToInt() * 5).coerceIn(65, 95)
                            if (stepped != currentSettings.autoOptimizeThresholdPercent) {
                                onUpdateSettings(
                                    currentSettings.copy(autoOptimizeThresholdPercent = stepped),
                                    null
                                )
                            }
                        },
                        valueRange = 65f..95f,
                        steps = 5,
                        colors = SliderDefaults.colors(
                            thumbColor = activeTheme.accentPrimary,
                            activeTrackColor = activeTheme.accentPrimary,
                            inactiveTrackColor = activeTheme.subCardBorder
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("65% (Agresivo)", color = activeTheme.textMuted, fontSize = 10.sp)
                        Text("85% (Recomendado)", color = activeTheme.textMuted, fontSize = 10.sp)
                        Text("95% (Conservador)", color = activeTheme.textMuted, fontSize = 10.sp)
                    }
                }

                // Purgar apps en espera en 1-Clic
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(activeTheme.subCardBg)
                        .border(1.dp, activeTheme.subCardBorder, RoundedCornerShape(8.dp))
                        .clickable {
                            val next = !currentSettings.purgeCachedAppsOnOneClick
                            onUpdateSettings(
                                currentSettings.copy(purgeCachedAppsOnOneClick = next),
                                null
                            )
                        }
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = currentSettings.purgeCachedAppsOnOneClick,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(
                                checkedColor = activeTheme.accentPrimary,
                                uncheckedColor = activeTheme.textSecondary,
                                checkmarkColor = activeTheme.accentPrimaryButtonFg
                            ),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Purgar Caché de RAM en espera al usar 'Optimizar Todo (1-Clic)'",
                            color = activeTheme.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Frecuencia de Monitoreo
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(activeTheme.cardBg)
                .border(1.dp, activeTheme.cardBorder, RoundedCornerShape(12.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "⚡ MONITOREO EN TIEMPO REAL",
                color = activeTheme.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )

            // Frecuencia de actualización
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(activeTheme.subCardBg)
                    .border(1.dp, activeTheme.subCardBorder, RoundedCornerShape(8.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = "Frecuencia de actualización de gráficos y telemetría:",
                    color = activeTheme.textPrimary,
                    fontSize = 12.5.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val intervals = listOf(
                        500 to "⚡ 0.5s",
                        1000 to "⏱️ 1.0s",
                        2000 to "🍃 2.0s"
                    )
                    intervals.forEach { (ms, label) ->
                        val selected = currentSettings.telemetryIntervalMs == ms
                        OutlinedButton(
                            onClick = {
                                onUpdateSettings(
                                    currentSettings.copy(telemetryIntervalMs = ms),
                                    String.format(
                                        Locale.US,
                                        "[Configuración] Intervalo del monitor ajustado a %.1fs.",
                                        ms / 1000.0
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) activeTheme.accentSecondaryBorder else activeTheme.secondaryButtonBorder
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) activeTheme.accentSecondaryBg else activeTheme.secondaryButtonBg,
                                contentColor = if (selected) activeTheme.accentSecondaryFg else activeTheme.textPrimary
                            ),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

