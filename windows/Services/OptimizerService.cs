using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Security.Principal;
using System.Threading.Tasks;
using Microsoft.Win32.SafeHandles;

namespace SylverOptimizer.Services;

/// <summary>
/// Resultado de una acción sobre la RAM. <see cref="FreedRamMb"/> es el aumento medido de memoria física
/// disponible (0 si no subió). <see cref="CachePurgedMb"/> es cuánto bajó la caché del sistema al purgar
/// la Standby List; esa caché ya contaba como memoria disponible, así que no se suma como RAM liberada.
/// </summary>
public sealed record RamOptimizationResult(
    bool Success,
    int ProcessesTrimmed,
    int ProcessesProtectedOrSkipped,
    double FreedRamMb,
    double CachePurgedMb,
    bool StandbyPurgedKernel,
    string SummaryMessage);

public sealed record DiskCacheScanResult(
    int FileCount,
    double TotalSizeMb,
    string DetailsMessage);

public sealed record DiskCacheCleanResult(
    int FilesDeleted,
    int FilesInUseSkipped,
    int FilesRecentKept,
    double FreedDiskMb,
    bool DnsFlushed,
    string SummaryMessage);

public sealed class OptimizerService : IRamOptimizer
{
    public bool IsRunningAsAdmin { get; }

    public OptimizerService()
    {
        IsRunningAsAdmin = CheckIsAdministrator();
        if (IsRunningAsAdmin)
        {
            EnablePrivilege(NativeMethods.SE_PROFILE_SINGLE_PROCESS_NAME);
            EnablePrivilege(NativeMethods.SE_INCREASE_QUOTA_NAME);
        }
    }

    private static bool CheckIsAdministrator()
    {
        try
        {
            using var identity = WindowsIdentity.GetCurrent();
            var principal = new WindowsPrincipal(identity);
            return principal.IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch
        {
            return false;
        }
    }

    public bool TryRestartAsAdministrator()
    {
        try
        {
            string? exePath = Environment.ProcessPath;
            if (string.IsNullOrWhiteSpace(exePath))
            {
                return false;
            }

            var startInfo = new ProcessStartInfo
            {
                FileName = exePath,
                // La instancia nueva espera a que esta libere el mutex de instancia única en vez de salir
                Arguments = SingleInstanceGuard.ElevatedRelaunchArgument,
                UseShellExecute = true,
                Verb = "runas"
            };

            Process.Start(startInfo);
            return true;
        }
        catch
        {
            // El usuario canceló el cuadro de diálogo UAC
            return false;
        }
    }

    private static bool EnablePrivilege(string privilegeName)
    {
        IntPtr tokenHandle = IntPtr.Zero;
        try
        {
            if (!NativeMethods.OpenProcessToken(
                    NativeMethods.GetCurrentProcess(),
                    NativeMethods.TOKEN_ADJUST_PRIVILEGES | NativeMethods.TOKEN_QUERY,
                    out tokenHandle))
            {
                return false;
            }

            if (!NativeMethods.LookupPrivilegeValue(null, privilegeName, out var luid))
            {
                return false;
            }

            var tp = new NativeMethods.TOKEN_PRIVILEGES
            {
                PrivilegeCount = 1,
                Luid = luid,
                Attributes = NativeMethods.SE_PRIVILEGE_ENABLED
            };

            return NativeMethods.AdjustTokenPrivileges(
                tokenHandle,
                false,
                ref tp,
                0,
                IntPtr.Zero,
                IntPtr.Zero);
        }
        catch
        {
            return false;
        }
        finally
        {
            if (tokenHandle != IntPtr.Zero)
            {
                NativeMethods.CloseHandle(tokenHandle);
            }
        }
    }

    private static (ulong AvailableBytes, ulong CacheBytes) GetCurrentMemoryState()
    {
        var mem = NativeMethods.MEMORYSTATUSEX.Create();
        NativeMethods.GlobalMemoryStatusEx(ref mem);

        ulong cacheBytes = 0;
        uint perfSize = (uint)System.Runtime.InteropServices.Marshal.SizeOf<NativeMethods.PERFORMANCE_INFORMATION>();
        if (NativeMethods.GetPerformanceInfo(out var perf, perfSize))
        {
            cacheBytes = perf.SystemCache.ToUInt64() * perf.PageSize.ToUInt64();
        }

        return (mem.ullAvailPhys, cacheBytes);
    }

    /// <summary>
    /// Libera la memoria RAM (Working Sets) de todos los procesos accesibles. Como Administrador lo
    /// hace el kernel en una sola llamada; si no, se recorta cada proceso con EmptyWorkingSet.
    /// </summary>
    public Task<RamOptimizationResult> ReleaseRamWorkingSetsAsync()
    {
        return Task.Run(() =>
        {
            var (availBefore, _) = GetCurrentMemoryState();
            int trimmedCount = 0;
            int skippedCount = 0;

            // MemoryEmptyWorkingSets ya recorta todos los procesos: hacerlo además uno por uno
            // repetía el mismo trabajo
            bool trimmedByKernel = IsRunningAsAdmin && TryEmptyAllWorkingSetsViaKernel();
            if (!trimmedByKernel)
            {
                TrimEachProcessWorkingSet(out trimmedCount, out skippedCount);
            }

            // Solo cuenta lo que subió la memoria disponible: las páginas recortadas que quedan en la
            // lista de modificadas todavía no están disponibles
            var (availAfter, _) = GetCurrentMemoryState();
            double availGainMb = BytesGainToMb(availBefore, availAfter);

            string summary = trimmedByKernel
                ? $"Memoria disponible: +{availGainMb:N1} MB (el kernel recortó los working sets de todos los procesos)."
                : $"Memoria disponible: +{availGainMb:N1} MB ({trimmedCount} procesos recortados, {skippedCount} omitidos por protección o falta de acceso).";

            return new RamOptimizationResult(
                Success: true,
                ProcessesTrimmed: trimmedCount,
                ProcessesProtectedOrSkipped: skippedCount,
                FreedRamMb: availGainMb,
                CachePurgedMb: 0,
                StandbyPurgedKernel: false,
                SummaryMessage: summary);
        });
    }

    /// <summary>
    /// Pide al kernel que recorte los working sets de todos los procesos (MemoryEmptyWorkingSets).
    /// Requiere permisos de Administrador; devuelve false si el kernel rechazó la llamada.
    /// </summary>
    private static bool TryEmptyAllWorkingSetsViaKernel()
    {
        EnablePrivilege(NativeMethods.SE_PROFILE_SINGLE_PROCESS_NAME);
        int cmdEmptyWs = (int)NativeMethods.SYSTEM_MEMORY_LIST_COMMAND.MemoryEmptyWorkingSets;
        uint status = NativeMethods.NtSetSystemInformation(
            NativeMethods.SystemMemoryListInformation,
            ref cmdEmptyWs,
            sizeof(int));
        return status == 0;
    }

    /// <summary>
    /// Recorta con EmptyWorkingSet el working set de cada proceso accesible. Se omiten el proceso
    /// Idle, System y esta app.
    /// </summary>
    private static void TrimEachProcessWorkingSet(out int trimmedCount, out int skippedCount)
    {
        trimmedCount = 0;
        skippedCount = 0;
        int currentPid = Environment.ProcessId;

        Process[] processes = Process.GetProcesses();
        foreach (var proc in processes)
        {
            try
            {
                if (proc.Id <= 4 || proc.Id == currentPid)
                {
                    skippedCount++;
                    continue;
                }

                if (NativeMethods.EmptyWorkingSet(proc.Handle))
                {
                    trimmedCount++;
                }
                else
                {
                    skippedCount++;
                }
            }
            catch
            {
                skippedCount++;
            }
            finally
            {
                proc.Dispose();
            }
        }
    }

    /// <summary>Aumento entre dos lecturas en MB, o 0 si no subió.</summary>
    private static double BytesGainToMb(ulong before, ulong after)
    {
        return after > before ? (after - before) / (1024.0 * 1024.0) : 0.0;
    }

    /// <summary>
    /// Purga la caché de memoria RAM en espera (Standby List y Modified Page List) mediante NtSetSystemInformation.
    /// </summary>
    public Task<RamOptimizationResult> PurgeRamStandbyCacheAsync()
    {
        return Task.Run(() =>
        {
            var (availBefore, cacheBefore) = GetCurrentMemoryState();

            EnablePrivilege(NativeMethods.SE_PROFILE_SINGLE_PROCESS_NAME);
            EnablePrivilege(NativeMethods.SE_INCREASE_QUOTA_NAME);

            int cmdFlushModified = (int)NativeMethods.SYSTEM_MEMORY_LIST_COMMAND.MemoryFlushModifiedList;
            NativeMethods.NtSetSystemInformation(
                NativeMethods.SystemMemoryListInformation,
                ref cmdFlushModified,
                sizeof(int));

            int cmdPurgeLowStandby = (int)NativeMethods.SYSTEM_MEMORY_LIST_COMMAND.MemoryPurgeLowPriorityStandbyList;
            NativeMethods.NtSetSystemInformation(
                NativeMethods.SystemMemoryListInformation,
                ref cmdPurgeLowStandby,
                sizeof(int));

            int cmdPurgeStandby = (int)NativeMethods.SYSTEM_MEMORY_LIST_COMMAND.MemoryPurgeStandbyList;
            uint status = NativeMethods.NtSetSystemInformation(
                NativeMethods.SystemMemoryListInformation,
                ref cmdPurgeStandby,
                sizeof(int));

            bool kernelSuccess = status == 0;

            var (availAfter, cacheAfter) = GetCurrentMemoryState();

            // La Standby List ya contaba como memoria disponible: vaciarla descarta caché pero casi
            // no cambia la memoria disponible, así que ambos valores se informan por separado
            double cachePurgedMb = BytesGainToMb(cacheAfter, cacheBefore);
            double availGainMb = BytesGainToMb(availBefore, availAfter);

            if (!kernelSuccess)
            {
                return new RamOptimizationResult(
                    Success: false,
                    ProcessesTrimmed: 0,
                    ProcessesProtectedOrSkipped: 0,
                    FreedRamMb: 0,
                    CachePurgedMb: 0,
                    StandbyPurgedKernel: false,
                    SummaryMessage: "Para vaciar la Standby List del kernel de Windows 11 se requieren permisos de Administrador. Haz clic en 'Elevar a Administrador' arriba a la derecha.");
            }

            string msg = cachePurgedMb >= 1.0
                ? $"Standby List vaciada: {cachePurgedMb:N1} MB de caché descartados (memoria disponible: +{availGainMb:N1} MB)."
                : $"Standby List vaciada: la caché en espera ya estaba casi vacía (memoria disponible: +{availGainMb:N1} MB).";

            return new RamOptimizationResult(
                Success: true,
                ProcessesTrimmed: 0,
                ProcessesProtectedOrSkipped: 0,
                FreedRamMb: availGainMb,
                CachePurgedMb: cachePurgedMb,
                StandbyPurgedKernel: true,
                SummaryMessage: msg);
        });
    }

    /// <summary>
    /// Libera el Working Set de un proceso específico por PID en un hilo de fondo: EmptyWorkingSet sobre un
    /// proceso grande puede tardar y no debe congelar la interfaz.
    /// </summary>
    public Task<(bool Success, double FreedMb, string Message)> TrimSingleProcessAsync(int pid, string processName)
    {
        return Task.Run(() => TrimSingleProcess(pid, processName));
    }

    /// <summary>
    /// Libera el Working Set de un proceso específico por PID. FreedMb es el aumento medido de memoria
    /// disponible; el mensaje informa además cuánto bajó el working set del proceso.
    /// </summary>
    private (bool Success, double FreedMb, string Message) TrimSingleProcess(int pid, string processName)
    {
        try
        {
            var (availBefore, _) = GetCurrentMemoryState();
            using var proc = Process.GetProcessById(pid);
            long wsBefore = proc.WorkingSet64;
            bool ok = NativeMethods.EmptyWorkingSet(proc.Handle);
            if (!ok)
            {
                return (false, 0, $"El proceso '{processName}' (PID {pid}) está protegido por el sistema.");
            }

            proc.Refresh();
            long wsAfter = proc.WorkingSet64;
            var (availAfter, _) = GetCurrentMemoryState();

            double wsReducedMb = wsBefore > wsAfter ? (wsBefore - wsAfter) / (1024.0 * 1024.0) : 0.0;
            double availGainMb = BytesGainToMb(availBefore, availAfter);
            return (true, availGainMb,
                $"Proceso '{processName}' (PID {pid}): working set reducido en {wsReducedMb:N1} MB; memoria disponible +{availGainMb:N1} MB.");
        }
        catch (Exception ex)
        {
            return (false, 0, $"No se pudo optimizar '{processName}' (PID {pid}): {ex.Message}");
        }
    }

    /// <summary>
    /// Opciones de enumeración del escaneo y la limpieza: omiten junctions, symlinks y demás puntos
    /// de reparación para no salir de la carpeta de caché. AttributesToSkip reemplaza el valor
    /// predeterminado (Hidden | System), así que los temporales ocultos se siguen incluyendo.
    /// </summary>
    private static readonly EnumerationOptions SafeEnumeration = new()
    {
        AttributesToSkip = FileAttributes.ReparsePoint,
        IgnoreInaccessible = true,
        RecurseSubdirectories = false
    };

    /// <summary>
    /// Antigüedad mínima para limpiar un archivo. Un temporal reciente puede seguir haciendo falta
    /// aunque esté cerrado (instaladores pendientes de reinicio, apps que lo vuelven a abrir).
    /// </summary>
    internal static readonly TimeSpan MinCleanupAge = TimeSpan.FromDays(7);

    internal enum DeleteOutcome
    {
        /// <summary>La entrada quedó marcada para borrado.</summary>
        Deleted,

        /// <summary>En uso, de solo lectura, sin permisos o carpeta no vacía.</summary>
        Failed,

        /// <summary>Punto de reparación o ruta real fuera de la carpeta raíz: no se toca.</summary>
        Ignored,

        /// <summary>Creada o modificada después del corte de antigüedad: se conserva.</summary>
        TooRecent
    }

    /// <summary>Contadores de una pasada de limpieza.</summary>
    internal sealed class CleanupTally
    {
        public int Deleted;
        public int InUseSkipped;
        public int RecentKept;
        public long FreedBytes;

        public void Add(DeleteOutcome outcome, long sizeBytes)
        {
            switch (outcome)
            {
                case DeleteOutcome.Deleted:
                    Deleted++;
                    FreedBytes += sizeBytes;
                    break;
                case DeleteOutcome.Failed:
                    // Archivo en uso por un proceso activo, de solo lectura o sin permisos: se omite sin riesgo
                    InUseSkipped++;
                    break;
                case DeleteOutcome.TooRecent:
                    RecentKept++;
                    break;
            }
        }
    }

    /// <summary>
    /// Un archivo es candidato si no se creó ni se modificó después del corte. Se miran ambas fechas
    /// porque al extraer un comprimido se conserva la fecha de modificación original, pero la de
    /// creación es la de la extracción.
    /// </summary>
    internal static bool IsFileOldEnough(DateTime creationUtc, DateTime lastWriteUtc, DateTime cutoffUtc)
    {
        return creationUtc < cutoffUtc && lastWriteUtc < cutoffUtc;
    }

    /// <summary>
    /// Convierte un FILETIME a UTC. Una fecha inválida se trata como muy reciente para conservar el archivo.
    /// </summary>
    private static DateTime FileTimeToUtc(NativeMethods.FILETIME fileTime)
    {
        try
        {
            return DateTime.FromFileTimeUtc((long)fileTime.ToUInt64());
        }
        catch (ArgumentOutOfRangeException)
        {
            return DateTime.MaxValue;
        }
    }

    private static string? GetFinalPath(SafeFileHandle handle)
    {
        var buffer = new char[512];
        uint length = NativeMethods.GetFinalPathNameByHandleW(
            handle, buffer, (uint)buffer.Length, NativeMethods.FILE_NAME_NORMALIZED_DOS);

        if (length >= buffer.Length)
        {
            // El búfer no alcanzó: length trae el tamaño necesario
            buffer = new char[length];
            length = NativeMethods.GetFinalPathNameByHandleW(
                handle, buffer, (uint)buffer.Length, NativeMethods.FILE_NAME_NORMALIZED_DOS);
        }

        return length == 0 || length >= buffer.Length ? null : new string(buffer, 0, (int)length);
    }

    /// <summary>
    /// Devuelve la ruta real de una carpeta raíz de limpieza. La raíz sí se resuelve aunque sea un
    /// enlace (por ejemplo, %TEMP% redirigido a otra unidad por el usuario).
    /// </summary>
    internal static string? ResolveRootFinalPath(string rootPath)
    {
        using SafeFileHandle handle = NativeMethods.CreateFileW(
            rootPath,
            NativeMethods.FILE_READ_ATTRIBUTES,
            NativeMethods.FILE_SHARE_READ | NativeMethods.FILE_SHARE_WRITE | NativeMethods.FILE_SHARE_DELETE,
            IntPtr.Zero,
            NativeMethods.OPEN_EXISTING,
            NativeMethods.FILE_FLAG_BACKUP_SEMANTICS,
            IntPtr.Zero);

        if (handle.IsInvalid)
        {
            return null;
        }

        return GetFinalPath(handle)?.TrimEnd('\\');
    }

    /// <summary>
    /// Borra un archivo o una carpeta vacía a través de su handle. La entrada se abre sin seguir
    /// puntos de reparación, se comprueba que su ruta real siga dentro de la carpeta raíz y se marca
    /// para borrado sobre ese mismo handle. Si alguien cambia una carpeta intermedia por una junction
    /// entre la enumeración y el borrado, la ruta real queda fuera de la raíz y no se borra nada.
    /// Solo se borran entradas anteriores a <paramref name="cutoffUtc"/>.
    /// </summary>
    internal static DeleteOutcome TryDeleteWithinRoot(
        string path,
        string rootFinalPath,
        DateTime cutoffUtc,
        out long sizeBytes)
    {
        sizeBytes = 0;

        using SafeFileHandle handle = NativeMethods.CreateFileW(
            path,
            NativeMethods.DELETE | NativeMethods.FILE_READ_ATTRIBUTES,
            NativeMethods.FILE_SHARE_READ | NativeMethods.FILE_SHARE_WRITE | NativeMethods.FILE_SHARE_DELETE,
            IntPtr.Zero,
            NativeMethods.OPEN_EXISTING,
            NativeMethods.FILE_FLAG_BACKUP_SEMANTICS | NativeMethods.FILE_FLAG_OPEN_REPARSE_POINT,
            IntPtr.Zero);

        if (handle.IsInvalid)
        {
            // En uso por un proceso que no comparte el borrado, o sin permisos
            return DeleteOutcome.Failed;
        }

        if (!NativeMethods.GetFileInformationByHandle(handle, out var info))
        {
            return DeleteOutcome.Failed;
        }

        if ((info.FileAttributes & NativeMethods.FILE_ATTRIBUTE_REPARSE_POINT) != 0)
        {
            return DeleteOutcome.Ignored;
        }

        string? finalPath = GetFinalPath(handle);
        if (finalPath == null ||
            !finalPath.StartsWith(rootFinalPath + "\\", StringComparison.OrdinalIgnoreCase))
        {
            return DeleteOutcome.Ignored;
        }

        DateTime creationUtc = FileTimeToUtc(info.CreationTime);
        bool isDirectory = (info.FileAttributes & NativeMethods.FILE_ATTRIBUTE_DIRECTORY) != 0;

        // En una carpeta la fecha de modificación cambia al borrar su contenido: solo cuenta la de creación
        bool oldEnough = isDirectory
            ? creationUtc < cutoffUtc
            : IsFileOldEnough(creationUtc, FileTimeToUtc(info.LastWriteTime), cutoffUtc);
        if (!oldEnough)
        {
            return DeleteOutcome.TooRecent;
        }

        if ((info.FileAttributes & NativeMethods.FILE_ATTRIBUTE_READONLY) != 0)
        {
            // Un archivo de solo lectura se respeta en vez de quitarle el atributo
            return DeleteOutcome.Failed;
        }

        var disposition = new NativeMethods.FILE_DISPOSITION_INFO { DeleteFile = 1 };
        if (!NativeMethods.SetFileInformationByHandle(
                handle,
                NativeMethods.FileDispositionInfo,
                ref disposition,
                (uint)System.Runtime.InteropServices.Marshal.SizeOf<NativeMethods.FILE_DISPOSITION_INFO>()))
        {
            return DeleteOutcome.Failed;
        }

        sizeBytes = (long)(((ulong)info.FileSizeHigh << 32) | info.FileSizeLow);
        return DeleteOutcome.Deleted;
    }

    /// <summary>
    /// Carpetas temporales que se limpian. Prefetch no se incluye: Windows lo usa para acelerar el
    /// arranque de las apps y borrarlo solo las hace más lentas hasta que lo vuelve a generar.
    /// </summary>
    private static List<string> GetSystemCacheDirectories()
    {
        var dirs = new List<string>();

        string userTemp = Path.GetTempPath();
        if (Directory.Exists(userTemp))
        {
            dirs.Add(userTemp);
        }

        string winDir = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        if (!string.IsNullOrWhiteSpace(winDir))
        {
            string winTemp = Path.Combine(winDir, "Temp");
            if (Directory.Exists(winTemp))
            {
                dirs.Add(winTemp);
            }
        }

        return dirs;
    }

    /// <summary>
    /// Escanea archivos temporales y caché de sistema (%TEMP%, Windows\Temp, Thumbcache).
    /// Solo cuenta lo que la limpieza borraría: archivos con más de <see cref="MinCleanupAge"/>.
    /// </summary>
    public Task<DiskCacheScanResult> ScanSystemCacheAsync()
    {
        return Task.Run(() =>
        {
            int count = 0;
            long totalBytes = 0;
            DateTime cutoffUtc = DateTime.UtcNow - MinCleanupAge;

            foreach (string dir in GetSystemCacheDirectories())
            {
                ScanDirectorySafe(dir, cutoffUtc, ref count, ref totalBytes);
            }

            // Caché de miniaturas de Windows Explorer
            string explorerCache = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                @"Microsoft\Windows\Explorer");
            if (Directory.Exists(explorerCache))
            {
                try
                {
                    foreach (var file in Directory.EnumerateFiles(explorerCache, "thumbcache_*.db", SafeEnumeration))
                    {
                        CountIfOldEnough(file, cutoffUtc, ref count, ref totalBytes);
                    }
                }
                catch
                {
                }
            }

            double mb = totalBytes / (1024.0 * 1024.0);
            return new DiskCacheScanResult(
                FileCount: count,
                TotalSizeMb: mb,
                DetailsMessage: $"Caché detectada: {mb:N1} MB en {count:N0} archivos temporales con más de {MinCleanupAge.TotalDays:N0} días.");
        });
    }

    private static void CountIfOldEnough(string file, DateTime cutoffUtc, ref int count, ref long totalBytes)
    {
        try
        {
            var fi = new FileInfo(file);
            if (IsFileOldEnough(fi.CreationTimeUtc, fi.LastWriteTimeUtc, cutoffUtc))
            {
                totalBytes += fi.Length;
                count++;
            }
        }
        catch
        {
        }
    }

    private static void ScanDirectorySafe(string path, DateTime cutoffUtc, ref int count, ref long totalBytes)
    {
        try
        {
            foreach (string file in Directory.EnumerateFiles(path, "*", SafeEnumeration))
            {
                CountIfOldEnough(file, cutoffUtc, ref count, ref totalBytes);
            }

            foreach (string subDir in Directory.EnumerateDirectories(path, "*", SafeEnumeration))
            {
                ScanDirectorySafe(subDir, cutoffUtc, ref count, ref totalBytes);
            }
        }
        catch
        {
        }
    }

    /// <summary>
    /// Limpia archivos temporales huérfanos (%TEMP%, Windows\Temp), caché de miniaturas inactivas y vacía la caché DNS.
    /// Los archivos en uso por Windows o aplicaciones abiertas son bloqueados por NTFS y se omiten de forma segura.
    /// Los archivos con menos de <see cref="MinCleanupAge"/> se conservan.
    /// </summary>
    public Task<DiskCacheCleanResult> CleanSystemCacheAsync(bool flushDns = true)
    {
        return Task.Run(() =>
        {
            var tally = new CleanupTally();
            DateTime cutoffUtc = DateTime.UtcNow - MinCleanupAge;

            foreach (string dir in GetSystemCacheDirectories())
            {
                string? rootFinalPath = ResolveRootFinalPath(dir);
                if (rootFinalPath == null)
                {
                    continue;
                }

                CleanDirectorySafe(dir, rootFinalPath, cutoffUtc, deleteRootDir: false, tally);
            }

            string explorerCache = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                @"Microsoft\Windows\Explorer");
            string? explorerFinalPath = Directory.Exists(explorerCache)
                ? ResolveRootFinalPath(explorerCache)
                : null;
            if (explorerFinalPath != null)
            {
                try
                {
                    foreach (var file in Directory.EnumerateFiles(explorerCache, "thumbcache_*.db", SafeEnumeration))
                    {
                        var outcome = TryDeleteWithinRoot(file, explorerFinalPath, cutoffUtc, out long len);
                        tally.Add(outcome, len);
                    }
                }
                catch
                {
                }
            }

            bool dnsFlushed = flushDns && FlushDnsCache();
            double freedMb = tally.FreedBytes / (1024.0 * 1024.0);

            string dnsText = dnsFlushed ? " + Caché DNS vaciada" : "";
            string msg = $"Caché del sistema limpiada: {freedMb:N1} MB eliminados ({tally.Deleted:N0} archivos borrados, " +
                $"{tally.InUseSkipped:N0} en uso omitidos, {tally.RecentKept:N0} de menos de {MinCleanupAge.TotalDays:N0} días conservados{dnsText}).";

            return new DiskCacheCleanResult(
                FilesDeleted: tally.Deleted,
                FilesInUseSkipped: tally.InUseSkipped,
                FilesRecentKept: tally.RecentKept,
                FreedDiskMb: freedMb,
                DnsFlushed: dnsFlushed,
                SummaryMessage: msg);
        });
    }

    internal static void CleanDirectorySafe(
        string path,
        string rootFinalPath,
        DateTime cutoffUtc,
        bool deleteRootDir,
        CleanupTally tally)
    {
        try
        {
            foreach (string file in Directory.EnumerateFiles(path, "*", SafeEnumeration))
            {
                var outcome = TryDeleteWithinRoot(file, rootFinalPath, cutoffUtc, out long len);
                tally.Add(outcome, len);
            }

            foreach (string subDir in Directory.EnumerateDirectories(path, "*", SafeEnumeration))
            {
                CleanDirectorySafe(subDir, rootFinalPath, cutoffUtc, deleteRootDir: true, tally);
            }

            if (deleteRootDir)
            {
                // Solo se borra si quedó vacía y es anterior al corte; si no, el borrado falla y se ignora
                TryDeleteWithinRoot(path, rootFinalPath, cutoffUtc, out _);
            }
        }
        catch
        {
        }
    }

    private static bool FlushDnsCache()
    {
        try
        {
            var psi = new ProcessStartInfo
            {
                FileName = "ipconfig.exe",
                Arguments = "/flushdns",
                CreateNoWindow = true,
                UseShellExecute = false,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };

            using var proc = Process.Start(psi);
            if (proc == null)
            {
                return false;
            }

            proc.WaitForExit(4000);
            return proc.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }
}
