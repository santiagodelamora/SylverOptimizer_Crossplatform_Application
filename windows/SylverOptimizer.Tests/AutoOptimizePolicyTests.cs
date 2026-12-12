using SylverOptimizer.Services;

namespace SylverOptimizer.Tests;

public class AutoOptimizePolicyTests
{
    private const int Threshold = 85;
    private static readonly DateTime T0 = new(2026, 1, 1, 0, 0, 0, DateTimeKind.Utc);

    [Fact]
    public void ShouldTrim_BelowThreshold_ReturnsFalse()
    {
        var policy = new AutoOptimizePolicy();

        Assert.False(policy.ShouldTrim(84.9, Threshold, T0));
    }

    [Fact]
    public void ShouldTrim_AtThresholdWhenArmed_ReturnsTrue()
    {
        var policy = new AutoOptimizePolicy();

        Assert.True(policy.ShouldTrim(85, Threshold, T0));
    }

    [Fact]
    public void AfterTrim_StaysDisarmedUntilRamDropsBelowRearmLevel()
    {
        var policy = new AutoOptimizePolicy();
        policy.RecordTrim(ramAfterPercent: 82, Threshold, T0);

        // 82 % está entre el umbral menos 5 (80) y el umbral: no se rearma aunque pase la espera
        Assert.False(policy.ShouldTrim(90, Threshold, T0.AddHours(1)));
        Assert.False(policy.IsArmed);

        // Al bajar del 80 % se rearma, y al volver a subir puede recortar
        Assert.False(policy.ShouldTrim(79, Threshold, T0.AddHours(1)));
        Assert.True(policy.IsArmed);
        Assert.True(policy.ShouldTrim(90, Threshold, T0.AddHours(1)));
    }

    [Fact]
    public void IneffectiveTrims_DoubleTheCooldownUpToTheMaximum()
    {
        var policy = new AutoOptimizePolicy();
        DateTime now = T0;
        var cooldowns = new List<TimeSpan>();

        for (int i = 0; i < 8; i++)
        {
            policy.RecordTrim(ramAfterPercent: 90, Threshold, now);
            cooldowns.Add(policy.Cooldown);
            now += TimeSpan.FromHours(2);
        }

        Assert.Equal(
            new[] { 2, 4, 8, 16, 30, 30, 30, 30 },
            cooldowns.Select(c => (int)c.TotalMinutes).ToArray());
    }

    [Fact]
    public void LastingTrim_ResetsTheCooldownToBase()
    {
        var policy = new AutoOptimizePolicy();
        policy.RecordTrim(ramAfterPercent: 90, Threshold, T0);
        Assert.Equal(TimeSpan.FromMinutes(2), policy.Cooldown);

        // Un recorte que baja la RAM y llega mucho después de la espera devuelve la espera base
        policy.RecordTrim(ramAfterPercent: 60, Threshold, T0.AddHours(1));
        Assert.Equal(AutoOptimizePolicy.BaseCooldown, policy.Cooldown);
    }

    [Fact]
    public void RamThatRefillsQuickly_TrimsAtGrowingIntervals()
    {
        // La RAM baja a 70 % tras cada recorte y vuelve a 90 % a los 30 s: antes había 120 recortes en 2 h
        var policy = new AutoOptimizePolicy();
        var trims = new List<int>();

        for (int second = 0; second < 7200; second++)
        {
            int sinceLastTrim = trims.Count > 0 ? second - trims[^1] : int.MaxValue;
            double ram = sinceLastTrim < 30 ? 70 : 90;
            DateTime now = T0.AddSeconds(second);

            if (policy.ShouldTrim(ram, Threshold, now))
            {
                trims.Add(second);
                policy.RecordTrim(ramAfterPercent: 70, Threshold, now);
            }
        }

        Assert.Equal(new[] { 0, 60, 180, 420, 900, 1860, 3660, 5460 }, trims);
    }

    [Fact]
    public void Reset_RestoresArmedStateAndBaseCooldown()
    {
        var policy = new AutoOptimizePolicy();
        policy.RecordTrim(ramAfterPercent: 90, Threshold, T0);

        policy.Reset();

        Assert.True(policy.IsArmed);
        Assert.Equal(AutoOptimizePolicy.BaseCooldown, policy.Cooldown);
        Assert.True(policy.ShouldTrim(90, Threshold, T0));
    }
}
