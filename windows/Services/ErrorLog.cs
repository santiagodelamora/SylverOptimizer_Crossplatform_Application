using System;
using System.IO;

namespace SylverOptimizer.Services;

/// <summary>
/// Registro en disco de errores no controlados, en %LocalAppData%\SylverOptimizer\errors.log. Sirve sobre
/// todo para los errores que cierran la app sin poder mostrarse en pantalla.
/// </summary>
internal static class ErrorLog
{
    /// <summary>Al superar este tamaño el archivo se reinicia, para que no crezca sin límite.</summary>
    private const long MaxBytes = 1024 * 1024;

    private static readonly object Sync = new();

    public static string FilePath { get; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "SylverOptimizer",
        "errors.log");

    public static void Write(string source, Exception exception)
    {
        try
        {
            lock (Sync)
            {
                string? dir = Path.GetDirectoryName(FilePath);
                if (!string.IsNullOrWhiteSpace(dir))
                {
                    Directory.CreateDirectory(dir);
                }

                var info = new FileInfo(FilePath);
                if (info.Exists && info.Length > MaxBytes)
                {
                    File.Delete(FilePath);
                }

                File.AppendAllText(
                    FilePath,
                    $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] {source}{Environment.NewLine}{exception}{Environment.NewLine}{Environment.NewLine}");
            }
        }
        catch
        {
            // Sin acceso al disco no queda dónde registrar el error
        }
    }
}
