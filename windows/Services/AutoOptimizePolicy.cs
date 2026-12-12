using System;

namespace SylverOptimizer.Services;

/// <summary>
/// Decide cuándo la auto-optimización vuelve a recortar la RAM, para no hacerlo en bucle mientras
/// un juego o un navegador la mantiene alta:
/// - Histéresis: tras un recorte queda desarmada hasta que la RAM baja del umbral menos
///   <see cref="RearmMarginPercent"/> puntos.
/// - Espera creciente: si el recorte no bajó la RAM del umbral, o si vuelve a hacer falta antes de que
///   pasen <see cref="EffectWindow"/> después de la espera, la espera mínima entre recortes se duplica
///   hasta <see cref="MaxCooldown"/>. Un recorte que dura vuelve la espera a <see cref="BaseCooldown"/>.
/// </summary>
public sealed class AutoOptimizePolicy
{
    public const double RearmMarginPercent = 5.0;

    public static readonly TimeSpan BaseCooldown = TimeSpan.FromSeconds(60);
    public static readonly TimeSpan MaxCooldown = TimeSpan.FromMinutes(30);
    public static readonly TimeSpan EffectWindow = TimeSpan.FromMinutes(5);

    private DateTime _lastTrimUtc = DateTime.MinValue;

    /// <summary>false desde un recorte hasta que la RAM baja lo suficiente.</summary>
    public bool IsArmed { get; private set; } = true;

    /// <summary>Espera mínima entre dos recortes automáticos.</summary>
    public TimeSpan Cooldown { get; private set; } = BaseCooldown;

    public void Reset()
    {
        IsArmed = true;
        Cooldown = BaseCooldown;
        _lastTrimUtc = DateTime.MinValue;
    }

    /// <summary>
    /// Se llama en cada lectura de telemetría. Vuelve a armar la política si la RAM bajó lo suficiente
    /// y devuelve true si corresponde recortar ahora.
    /// </summary>
    public bool ShouldTrim(double ramPercent, int thresholdPercent, DateTime nowUtc)
    {
        if (!IsArmed && ramPercent < thresholdPercent - RearmMarginPercent)
        {
            IsArmed = true;
        }

        return IsArmed && ramPercent >= thresholdPercent && nowUtc - _lastTrimUtc >= Cooldown;
    }

    /// <summary>
    /// Registra un recorte automático (<paramref name="trimStartUtc"/> es cuando empezó) y el uso de RAM
    /// medido después. Devuelve true si la espera mínima aumentó.
    /// </summary>
    public bool RecordTrim(double ramAfterPercent, int thresholdPercent, DateTime trimStartUtc)
    {
        bool cameBackSoon = trimStartUtc - _lastTrimUtc < Cooldown + EffectWindow;
        bool ineffective = ramAfterPercent >= thresholdPercent;

        _lastTrimUtc = trimStartUtc;
        IsArmed = false;

        if (ineffective || cameBackSoon)
        {
            var doubled = TimeSpan.FromTicks(Math.Min(Cooldown.Ticks * 2, MaxCooldown.Ticks));
            bool increased = doubled > Cooldown;
            Cooldown = doubled;
            return increased;
        }

        Cooldown = BaseCooldown;
        return false;
    }
}
