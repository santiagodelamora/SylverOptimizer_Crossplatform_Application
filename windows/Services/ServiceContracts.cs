using System.Collections.Generic;
using System.Threading.Tasks;

namespace SylverOptimizer.Services;

// Contratos de los servicios que usa DashboardViewModel. Las implementaciones reales usan APIs de
// Windows; los tests del ViewModel usan dobles en memoria.

/// <summary>Ajustes persistentes (sin los temas de color, que dependen de WPF).</summary>
public interface ISettingsStore
{
    AppSettingsData Current { get; }

    void SaveSettings();

    void ResetToDefaults();
}

/// <summary>Telemetría del sistema y procesos con mayor uso de RAM.</summary>
public interface ISystemMonitor
{
    string CpuModelName { get; }

    int LogicalCores { get; }

    SystemMetricsSnapshot GetMetricsSnapshot();

    List<ProcessMemoryItem> GetTopRamProcesses(int count = 12);
}

/// <summary>Liberación de RAM, purga de la Standby List y limpieza de temporales.</summary>
public interface IRamOptimizer
{
    bool IsRunningAsAdmin { get; }

    Task<RamOptimizationResult> ReleaseRamWorkingSetsAsync();

    Task<RamOptimizationResult> PurgeRamStandbyCacheAsync();

    Task<(bool Success, double FreedMb, string Message)> TrimSingleProcessAsync(int pid, string processName);

    Task<DiskCacheScanResult> ScanSystemCacheAsync();

    Task<DiskCacheCleanResult> CleanSystemCacheAsync(bool flushDns = true);

    bool TryRestartAsAdministrator();
}
