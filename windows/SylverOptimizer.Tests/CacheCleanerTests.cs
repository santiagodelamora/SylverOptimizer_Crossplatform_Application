using System.Diagnostics;
using SylverOptimizer.Services;

namespace SylverOptimizer.Tests;

/// <summary>
/// Limpieza de carpetas temporales sobre un árbol de prueba propio (nunca sobre %TEMP% real).
/// </summary>
public sealed class CacheCleanerTests : IDisposable
{
    private static readonly DateTime OldUtc = DateTime.UtcNow.AddDays(-30);
    private static readonly DateTime CutoffUtc = DateTime.UtcNow - OptimizerService.MinCleanupAge;

    private readonly string _baseDir = Path.Combine(Path.GetTempPath(), "SylverOptimizer.Tests", Guid.NewGuid().ToString("N"));
    private readonly string _root;
    private readonly string _victim;

    public CacheCleanerTests()
    {
        _root = Path.Combine(_baseDir, "root");
        _victim = Path.Combine(_baseDir, "victim");
        Directory.CreateDirectory(_root);
        Directory.CreateDirectory(_victim);
    }

    public void Dispose()
    {
        // La junction se borra primero como enlace para no tocar su destino
        string link = Path.Combine(_root, "link");
        if (Directory.Exists(link))
        {
            Directory.Delete(link);
        }

        foreach (string file in Directory.EnumerateFiles(_baseDir, "*", SearchOption.AllDirectories))
        {
            File.SetAttributes(file, FileAttributes.Normal);
        }

        Directory.Delete(_baseDir, recursive: true);
    }

    private string MakeFile(string relativePath, string content, bool old)
    {
        string path = Path.Combine(_root, relativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllText(path, content);
        if (old)
        {
            File.SetCreationTimeUtc(path, OldUtc);
            File.SetLastWriteTimeUtc(path, OldUtc);
        }

        return path;
    }

    private string MakeVictimFileAndJunction()
    {
        string victimFile = Path.Combine(_victim, "v.txt");
        File.WriteAllText(victimFile, "no se debe borrar");
        File.SetCreationTimeUtc(victimFile, OldUtc);
        File.SetLastWriteTimeUtc(victimFile, OldUtc);

        string link = Path.Combine(_root, "link");
        using var mklink = Process.Start(new ProcessStartInfo("cmd.exe", $"/c mklink /J \"{link}\" \"{_victim}\"")
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true
        })!;
        mklink.WaitForExit();
        Assert.True((File.GetAttributes(link) & FileAttributes.ReparsePoint) != 0, "No se pudo crear la junction de prueba");
        return victimFile;
    }

    private (OptimizerService.CleanupTally Tally, string RootFinalPath) Clean()
    {
        string rootFinalPath = OptimizerService.ResolveRootFinalPath(_root)!;
        var tally = new OptimizerService.CleanupTally();
        OptimizerService.CleanDirectorySafe(_root, rootFinalPath, CutoffUtc, deleteRootDir: false, tally);
        return (tally, rootFinalPath);
    }

    [Fact]
    public void DeletesOldFilesAndKeepsRecentOnes()
    {
        string oldFile = MakeFile("old.tmp", "1234", old: true);
        string recentFile = MakeFile("new.tmp", "12", old: false);

        var (tally, _) = Clean();

        Assert.False(File.Exists(oldFile));
        Assert.True(File.Exists(recentFile));
        Assert.Equal(1, tally.Deleted);
        Assert.Equal(1, tally.RecentKept);
        Assert.Equal(4, tally.FreedBytes);
    }

    [Fact]
    public void KeepsExtractedFileWithOldWriteTimeButRecentCreation()
    {
        string extracted = MakeFile("extracted.tmp", "123", old: false);
        File.SetLastWriteTimeUtc(extracted, OldUtc);

        var (tally, _) = Clean();

        Assert.True(File.Exists(extracted));
        Assert.Equal(1, tally.RecentKept);
    }

    [Fact]
    public void KeepsReadOnlyAndLockedFiles()
    {
        string readOnly = MakeFile("ro.tmp", "ro", old: true);
        File.SetAttributes(readOnly, FileAttributes.ReadOnly);
        string locked = MakeFile("locked.tmp", "l", old: true);

        using (new FileStream(locked, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            var (tally, _) = Clean();
            Assert.Equal(2, tally.InUseSkipped);
        }

        Assert.True(File.Exists(readOnly));
        Assert.True(File.Exists(locked));
    }

    [Fact]
    public void RemovesOldEmptyFoldersButKeepsRecentOnes()
    {
        MakeFile(Path.Combine("olddir", "o.tmp"), "123456", old: true);
        Directory.SetCreationTimeUtc(Path.Combine(_root, "olddir"), OldUtc);
        MakeFile(Path.Combine("newdir", "o.tmp"), "12345", old: true);

        Clean();

        Assert.False(Directory.Exists(Path.Combine(_root, "olddir")));
        Assert.True(Directory.Exists(Path.Combine(_root, "newdir")));
        Assert.False(File.Exists(Path.Combine(_root, "newdir", "o.tmp")));
    }

    [Fact]
    public void DoesNotFollowJunctions()
    {
        string victimFile = MakeVictimFileAndJunction();

        Clean();

        Assert.True(File.Exists(victimFile));
        Assert.True(Directory.Exists(Path.Combine(_root, "link")));
    }

    [Fact]
    public void RefusesToDeleteThroughAJunction()
    {
        // Simula que una carpeta se cambió por una junction entre la enumeración y el borrado
        string victimFile = MakeVictimFileAndJunction();
        string rootFinalPath = OptimizerService.ResolveRootFinalPath(_root)!;

        var outcome = OptimizerService.TryDeleteWithinRoot(
            Path.Combine(_root, "link", "v.txt"), rootFinalPath, CutoffUtc, out _);

        Assert.Equal(OptimizerService.DeleteOutcome.Ignored, outcome);
        Assert.True(File.Exists(victimFile));
    }

    [Theory]
    [InlineData(-30, -30, true)]
    [InlineData(-30, -1, false)]
    [InlineData(-1, -30, false)]
    public void IsFileOldEnough_RequiresBothDatesBeforeCutoff(int creationDays, int writeDays, bool expected)
    {
        DateTime now = DateTime.UtcNow;

        bool result = OptimizerService.IsFileOldEnough(now.AddDays(creationDays), now.AddDays(writeDays), now.AddDays(-7));

        Assert.Equal(expected, result);
    }
}
