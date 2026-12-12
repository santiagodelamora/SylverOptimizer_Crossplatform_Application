using SylverOptimizer.Services;

namespace SylverOptimizer.Tests;

public class CpuUsageTests
{
    [Fact]
    public void KernelTimeIncludesIdle_ActiveTimeExcludesIt()
    {
        // kernel 80 (con 50 de idle) + user 20 = 100 de tiempo total; activo = 100 - 50 = 50 %
        double? percent = SystemMonitorService.CalculateCpuUsagePercent(idleDelta: 50, kernelDelta: 80, userDelta: 20);

        Assert.Equal(50.0, percent);
    }

    [Fact]
    public void FullyIdle_ReturnsZero()
    {
        Assert.Equal(0.0, SystemMonitorService.CalculateCpuUsagePercent(idleDelta: 100, kernelDelta: 100, userDelta: 0));
    }

    [Fact]
    public void FullyBusy_ReturnsHundred()
    {
        Assert.Equal(100.0, SystemMonitorService.CalculateCpuUsagePercent(idleDelta: 0, kernelDelta: 30, userDelta: 70));
    }

    [Fact]
    public void NoElapsedTime_ReturnsNull()
    {
        Assert.Null(SystemMonitorService.CalculateCpuUsagePercent(idleDelta: 0, kernelDelta: 0, userDelta: 0));
    }

    [Fact]
    public void IdleLargerThanTotal_IsClampedToZero()
    {
        Assert.Equal(0.0, SystemMonitorService.CalculateCpuUsagePercent(idleDelta: 150, kernelDelta: 100, userDelta: 0));
    }
}
