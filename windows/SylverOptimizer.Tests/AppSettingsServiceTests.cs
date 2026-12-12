using SylverOptimizer.Services;

namespace SylverOptimizer.Tests;

public sealed class AppSettingsServiceTests : IDisposable
{
    private readonly string _dir = Path.Combine(Path.GetTempPath(), "SylverOptimizer.Tests", Guid.NewGuid().ToString("N"));

    public AppSettingsServiceTests()
    {
        Directory.CreateDirectory(_dir);
    }

    public void Dispose()
    {
        Directory.Delete(_dir, recursive: true);
    }

    private string WriteSettings(string json)
    {
        string path = Path.Combine(_dir, "settings.json");
        File.WriteAllText(path, json);
        return path;
    }

    [Fact]
    public void MissingFile_UsesDefaultsWithStandbyPurgeOff()
    {
        var service = new AppSettingsService(Path.Combine(_dir, "settings.json"));

        Assert.False(service.Current.PurgeStandbyOnOneClick);
        Assert.Equal(85, service.Current.AutoOptimizeThresholdPercent);
        Assert.Equal(2, service.Current.SettingsVersion);
    }

    [Fact]
    public void OldFile_MigratesStandbyPurgeOffAndSavesVersion()
    {
        string path = WriteSettings("{\"ThemeId\":\"DarkGray\",\"PurgeStandbyOnOneClick\":true,\"FlushDnsOnClean\":false}");

        var service = new AppSettingsService(path);

        Assert.False(service.Current.PurgeStandbyOnOneClick);
        Assert.Equal(2, service.Current.SettingsVersion);
        Assert.Equal("DarkGray", service.Current.ThemeId);
        Assert.False(service.Current.FlushDnsOnClean);
        Assert.Contains("\"SettingsVersion\": 2", File.ReadAllText(path));
    }

    [Fact]
    public void CurrentVersionFile_KeepsTheUserChoice()
    {
        string path = WriteSettings("{\"SettingsVersion\":2,\"PurgeStandbyOnOneClick\":true}");

        var service = new AppSettingsService(path);

        Assert.True(service.Current.PurgeStandbyOnOneClick);
    }

    [Theory]
    [InlineData(120, 95)]
    [InlineData(10, 65)]
    [InlineData(80, 80)]
    public void Threshold_IsClampedTo65To95(int stored, int expected)
    {
        string path = WriteSettings($"{{\"SettingsVersion\":2,\"AutoOptimizeThresholdPercent\":{stored}}}");

        var service = new AppSettingsService(path);

        Assert.Equal(expected, service.Current.AutoOptimizeThresholdPercent);
    }

    [Fact]
    public void UnsupportedTelemetryInterval_FallsBackTo1000()
    {
        string path = WriteSettings("{\"SettingsVersion\":2,\"TelemetryIntervalMs\":750}");

        var service = new AppSettingsService(path);

        Assert.Equal(1000, service.Current.TelemetryIntervalMs);
    }

    [Fact]
    public void CorruptedFile_UsesDefaults()
    {
        string path = WriteSettings("{ esto no es JSON");

        var service = new AppSettingsService(path);

        Assert.Equal("EmeraldCyber", service.Current.ThemeId);
        Assert.False(service.Current.PurgeStandbyOnOneClick);
    }
}
