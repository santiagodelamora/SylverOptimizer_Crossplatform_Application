using SylverOptimizer.Services;
using SylverOptimizer.ViewModels;

namespace SylverOptimizer.Tests;

public class DashboardViewModelTests
{
    private static readonly DateTime T0 = new(2026, 1, 1, 12, 0, 0, DateTimeKind.Utc);

    private readonly FakeSettingsStore _settings = new();
    private readonly FakeMonitor _monitor = new();
    private readonly FakeOptimizer _optimizer = new();
    private DateTime _now = T0;

    private DashboardViewModel CreateViewModel() => new(_settings, _monitor, _optimizer, () => _now);

    [Fact]
    public async Task InitializeAsync_LogsStartupReadsTelemetryAndLoadsProcesses()
    {
        _monitor.RamPercent = 42;
        var vm = CreateViewModel();

        await vm.InitializeAsync();

        Assert.Equal(2, vm.ActivityLog.Count);
        Assert.Contains("Modo Usuario estándar", vm.ActivityLog[0]);
        Assert.Equal(42, vm.Snapshot!.RamUsagePercent);
        Assert.Equal(42, vm.RamHistory[^1]);
        Assert.Single(vm.TopProcesses);
    }

    [Fact]
    public async Task ReleaseRamAsync_AddsMeasuredGainAndReturnsReadingTakenAfter()
    {
        _optimizer.ReleaseResult = NewRamResult(freedMb: 300);
        var vm = CreateViewModel();
        _monitor.RamPercent = 61;

        var after = await vm.ReleaseRamAsync();

        Assert.Equal(300, vm.SessionFreedRamMb);
        Assert.Equal(61, after.RamUsagePercent);
        Assert.StartsWith("✅", vm.LastActionBannerText);
        Assert.False(vm.IsBusy);
    }

    [Fact]
    public async Task OneClick_AsStandardUser_SkipsStandbyPurgeAndCleansWithDnsSetting()
    {
        _settings.Current.PurgeStandbyOnOneClick = true;
        _settings.Current.FlushDnsOnClean = false;
        _optimizer.ReleaseResult = NewRamResult(freedMb: 200);
        _optimizer.CleanResult = NewCleanResult(freedMb: 50, dnsFlushed: false);
        _optimizer.ScanSizeMb = 12;
        var vm = CreateViewModel();

        await vm.OneClickOptimizeAsync();

        Assert.Equal(0, _optimizer.PurgeCalls);
        Assert.Equal(new[] { false }, _optimizer.CleanFlushDnsArgs);
        Assert.Equal(200, vm.SessionFreedRamMb);
        Assert.Equal(50, vm.SessionCleanedCacheMb);
        Assert.Equal($"{12.0:N1} MB", vm.DiskCacheSizeText);
        Assert.Contains($"+{200.0:N1} MB", vm.LastActionBannerText);
        Assert.DoesNotContain("caché en espera", vm.LastActionBannerText);
    }

    [Fact]
    public async Task OneClick_AsAdminWithPurgeEnabled_CountsStandbyGainButReportsCacheApart()
    {
        _optimizer.IsRunningAsAdmin = true;
        _settings.Current.PurgeStandbyOnOneClick = true;
        _optimizer.ReleaseResult = NewRamResult(freedMb: 200);
        _optimizer.PurgeResult = NewRamResult(freedMb: 100, cachePurgedMb: 900);
        var vm = CreateViewModel();

        await vm.OneClickOptimizeAsync();

        Assert.Equal(1, _optimizer.PurgeCalls);
        Assert.Equal(300, vm.SessionFreedRamMb);
        Assert.Contains($"+{300.0:N1} MB", vm.LastActionBannerText);
        Assert.Contains($"{900.0:N1} MB de caché en espera descartados", vm.LastActionBannerText);
    }

    [Fact]
    public async Task OneClick_AsAdminWithPurgeDisabled_SkipsStandbyPurge()
    {
        _optimizer.IsRunningAsAdmin = true;
        _settings.Current.PurgeStandbyOnOneClick = false;
        var vm = CreateViewModel();

        await vm.OneClickOptimizeAsync();

        Assert.Equal(0, _optimizer.PurgeCalls);
    }

    [Fact]
    public async Task PurgeStandbyAsync_WhenItFails_ShowsInfoAndKeepsCounter()
    {
        _optimizer.PurgeResult = NewRamResult(freedMb: 0, success: false);
        var vm = CreateViewModel();

        await vm.PurgeStandbyAsync();

        Assert.StartsWith("ℹ️", vm.LastActionBannerText);
        Assert.Equal(0, vm.SessionFreedRamMb);
    }

    [Fact]
    public async Task TrimProcessAsync_CountsOnlySuccessfulGains()
    {
        var vm = CreateViewModel();
        var item = new ProcessMemoryItem(1234, "app", 500, "500 MB");

        _optimizer.TrimResult = (true, 80, "ok");
        await vm.TrimProcessAsync(item);
        _optimizer.TrimResult = (false, 0, "acceso denegado");
        await vm.TrimProcessAsync(item);

        Assert.Equal(80, vm.SessionFreedRamMb);
        Assert.StartsWith("ℹ️", vm.LastActionBannerText);
        Assert.Equal(1234, _optimizer.LastTrimPid);
    }

    [Fact]
    public async Task Actions_WhileAnotherIsRunning_DoNothing()
    {
        var gate = new TaskCompletionSource<RamOptimizationResult>();
        _optimizer.ReleaseGate = gate.Task;
        var vm = CreateViewModel();

        var running = vm.ReleaseRamAsync();
        Assert.True(vm.IsBusy);

        await vm.OneClickOptimizeAsync();
        await vm.CleanCacheAsync();
        await vm.PurgeStandbyAsync();

        gate.SetResult(NewRamResult(freedMb: 10));
        await running;

        Assert.Equal(1, _optimizer.ReleaseCalls);
        Assert.Empty(_optimizer.CleanFlushDnsArgs);
        Assert.Equal(0, _optimizer.PurgeCalls);
        Assert.False(vm.IsBusy);
    }

    [Fact]
    public async Task TickAsync_AutoOptimizeTrimsOnceWhileRamStaysHigh()
    {
        _settings.Current.AutoOptimizeEnabled = true;
        _settings.Current.AutoOptimizeThresholdPercent = 85;
        _monitor.RamPercent = 90;
        var vm = CreateViewModel();

        await vm.TickAsync();
        _now = T0.AddMinutes(10);
        await vm.TickAsync();

        Assert.Equal(1, _optimizer.ReleaseCalls);
        Assert.Contains(vm.ActivityLog, line => line.Contains("no se volverá a recortar hasta que baje del"));
    }

    [Fact]
    public async Task TickAsync_AutoOptimizeDisabled_NeverTrims()
    {
        _settings.Current.AutoOptimizeEnabled = false;
        _monitor.RamPercent = 99;
        var vm = CreateViewModel();

        await vm.TickAsync();

        Assert.Equal(0, _optimizer.ReleaseCalls);
    }

    [Fact]
    public async Task SetAutoOptimize_ReenablingRearmsThePolicy()
    {
        _settings.Current.AutoOptimizeEnabled = true;
        _monitor.RamPercent = 90;
        var vm = CreateViewModel();
        await vm.TickAsync();

        vm.SetAutoOptimize(false);
        vm.SetAutoOptimize(true);
        await vm.TickAsync();

        Assert.Equal(2, _optimizer.ReleaseCalls);
        Assert.Equal(2, _settings.SaveCalls);
    }

    [Fact]
    public async Task TickAsync_RefreshesProcessListEveryFourTicks()
    {
        var vm = CreateViewModel();

        for (int i = 0; i < 8; i++)
        {
            await vm.TickAsync();
        }

        Assert.Equal(2, _monitor.TopProcessCalls);
    }

    [Fact]
    public void RefreshTelemetry_KeepsSixtyClampedPoints()
    {
        var vm = CreateViewModel();
        _monitor.RamPercent = 150;
        _monitor.CpuPercent = -5;

        for (int i = 0; i < 70; i++)
        {
            vm.RefreshTelemetry();
        }

        Assert.Equal(DashboardViewModel.HistoryMaxPoints, vm.RamHistory.Count);
        Assert.Equal(100, vm.RamHistory[^1]);
        Assert.Equal(0, vm.CpuHistory[^1]);
    }

    [Fact]
    public void RefreshTelemetry_NotifiesEvenWhenValuesRepeat()
    {
        var vm = CreateViewModel();
        int notifications = 0;
        vm.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(DashboardViewModel.Snapshot))
            {
                notifications++;
            }
        };

        vm.RefreshTelemetry();
        vm.RefreshTelemetry();

        Assert.Equal(2, notifications);
    }

    [Fact]
    public void AddLog_KeepsNewestFirstAndCapsEntries()
    {
        var vm = CreateViewModel();

        for (int i = 0; i < 120; i++)
        {
            vm.AddLog($"evento {i}");
        }

        Assert.Equal(DashboardViewModel.ActivityLogMaxEntries, vm.ActivityLog.Count);
        Assert.EndsWith("evento 119", vm.ActivityLog[0]);

        vm.ClearLog();
        Assert.Single(vm.ActivityLog);
    }

    [Fact]
    public void ReportUnexpectedError_SameErrorIsLoggedOncePerThirtySeconds()
    {
        var vm = CreateViewModel();

        vm.ReportUnexpectedError("falla");
        _now = T0.AddSeconds(10);
        vm.ReportUnexpectedError("falla");
        _now = T0.AddSeconds(31);
        vm.ReportUnexpectedError("falla");

        Assert.Equal(2, vm.ActivityLog.Count);
        Assert.Equal("⚠️ Error inesperado: falla", vm.LastActionBannerText);
    }

    [Fact]
    public void Settings_AreSavedAndThresholdIsClamped()
    {
        var vm = CreateViewModel();

        vm.SetAutoOptimizeThreshold(120);
        vm.SetCleaningOptions(flushDns: false, purgeStandbyOnOneClick: true);
        vm.SetTelemetryInterval(2000);

        Assert.Equal(95, _settings.Current.AutoOptimizeThresholdPercent);
        Assert.False(_settings.Current.FlushDnsOnClean);
        Assert.True(_settings.Current.PurgeStandbyOnOneClick);
        Assert.Equal(2000, _settings.Current.TelemetryIntervalMs);
        Assert.Equal(3, _settings.SaveCalls);
    }

    [Fact]
    public void ResetDefaults_ReplacesSettingsAndLogs()
    {
        _settings.Current.TelemetryIntervalMs = 500;
        var vm = CreateViewModel();

        vm.ResetDefaults();

        Assert.Equal(1000, vm.Settings.TelemetryIntervalMs);
        Assert.Contains("ajustes predeterminados", vm.ActivityLog[0]);
    }

    [Fact]
    public void TryRestartAsAdministrator_WhenCancelled_LogsAndKeepsRunning()
    {
        _optimizer.RestartAccepted = false;
        var vm = CreateViewModel();

        Assert.False(vm.TryRestartAsAdministrator());
        Assert.Contains("cancelada", vm.ActivityLog[0]);
    }

    [Fact]
    public void TryRestartAsAdministrator_WhenAlreadyAdmin_DoesNotRestart()
    {
        _optimizer.IsRunningAsAdmin = true;
        var vm = CreateViewModel();

        Assert.False(vm.TryRestartAsAdministrator());
        Assert.Equal(0, _optimizer.RestartCalls);
    }

    [Theory]
    [InlineData(67.9, LoadLevel.Normal)]
    [InlineData(68, LoadLevel.Moderate)]
    [InlineData(84.9, LoadLevel.Moderate)]
    [InlineData(85, LoadLevel.High)]
    public void GetLoadLevel_UsesGaugeThresholds(double percent, LoadLevel expected)
    {
        Assert.Equal(expected, DashboardViewModel.GetLoadLevel(percent));
    }

    [Theory]
    [InlineData(50, 69, LoadLevel.Normal)]
    [InlineData(50, 70, LoadLevel.Moderate)]
    [InlineData(68, 10, LoadLevel.Moderate)]
    [InlineData(50, 90, LoadLevel.High)]
    [InlineData(85, 10, LoadLevel.High)]
    public void DescribeHealth_CombinesRamAndCpuThresholds(double ram, double cpu, LoadLevel expected)
    {
        var (level, title) = DashboardViewModel.DescribeHealth(ram, cpu);

        Assert.Equal(expected, level);
        Assert.StartsWith("Estado del Sistema:", title);
    }

    [Fact]
    public void FormatSize_SwitchesToGigabytesFrom1024Mb()
    {
        Assert.Equal($"{512.0:N1} MB", DashboardViewModel.FormatSize(512));
        Assert.Equal($"{1.5:N2} GB", DashboardViewModel.FormatSize(1536));
    }

    private static RamOptimizationResult NewRamResult(double freedMb, double cachePurgedMb = 0, bool success = true) =>
        new(success, 3, 1, freedMb, cachePurgedMb, false, $"liberados {freedMb} MB");

    private static DiskCacheCleanResult NewCleanResult(double freedMb, bool dnsFlushed) =>
        new(10, 0, 0, freedMb, dnsFlushed, $"limpiados {freedMb} MB");

    private sealed class FakeSettingsStore : ISettingsStore
    {
        public AppSettingsData Current { get; private set; } = new();
        public int SaveCalls { get; private set; }

        public void SaveSettings() => SaveCalls++;

        public void ResetToDefaults() => Current = new AppSettingsData();
    }

    private sealed class FakeMonitor : ISystemMonitor
    {
        public double RamPercent { get; set; } = 50;
        public double CpuPercent { get; set; } = 10;
        public int TopProcessCalls { get; private set; }

        public string CpuModelName => "CPU de prueba";
        public int LogicalCores => 8;

        public SystemMetricsSnapshot GetMetricsSnapshot() =>
            new(CpuPercent, RamPercent, 16, 8, 8, 2, 10, 20, 8UL << 30, 2UL << 30, 200, 3000, 90000);

        public List<ProcessMemoryItem> GetTopRamProcesses(int count = 12)
        {
            TopProcessCalls++;
            return new List<ProcessMemoryItem> { new(1, "proceso", 100, "100 MB") };
        }
    }

    private sealed class FakeOptimizer : IRamOptimizer
    {
        public bool IsRunningAsAdmin { get; set; }
        public RamOptimizationResult ReleaseResult { get; set; } = NewRamResult(freedMb: 0);
        public Task<RamOptimizationResult>? ReleaseGate { get; set; }
        public RamOptimizationResult PurgeResult { get; set; } = NewRamResult(freedMb: 0);
        public DiskCacheCleanResult CleanResult { get; set; } = NewCleanResult(0, false);
        public (bool, double, string) TrimResult { get; set; } = (true, 0, "ok");
        public double ScanSizeMb { get; set; }
        public bool RestartAccepted { get; set; }

        public int ReleaseCalls { get; private set; }
        public int PurgeCalls { get; private set; }
        public int RestartCalls { get; private set; }
        public int? LastTrimPid { get; private set; }
        public List<bool> CleanFlushDnsArgs { get; } = new();

        public Task<RamOptimizationResult> ReleaseRamWorkingSetsAsync()
        {
            ReleaseCalls++;
            return ReleaseGate ?? Task.FromResult(ReleaseResult);
        }

        public Task<RamOptimizationResult> PurgeRamStandbyCacheAsync()
        {
            PurgeCalls++;
            return Task.FromResult(PurgeResult);
        }

        public Task<(bool Success, double FreedMb, string Message)> TrimSingleProcessAsync(int pid, string processName)
        {
            LastTrimPid = pid;
            return Task.FromResult(TrimResult);
        }

        public Task<DiskCacheScanResult> ScanSystemCacheAsync() =>
            Task.FromResult(new DiskCacheScanResult(5, ScanSizeMb, "escaneo"));

        public Task<DiskCacheCleanResult> CleanSystemCacheAsync(bool flushDns = true)
        {
            CleanFlushDnsArgs.Add(flushDns);
            return Task.FromResult(CleanResult);
        }

        public bool TryRestartAsAdministrator()
        {
            RestartCalls++;
            return RestartAccepted;
        }
    }
}
