# ⚡ SylverOptimizer — RAM & CPU Monitor with Temporary File Cleanup for Windows 11 & Android

> 🌐 **Language / Idioma:** [🇪🇸 Español](./README.md) | **🇺🇸 English**  
> 📖 **Documentation:** **[Detailed User Manual](./USER_MANUAL.en.md)** | **[Contribution Guide](./CONTRIBUTING.md)**

Real-time hardware telemetry suite with **100% native** versions for **Windows 10/11 (`C# / WPF / .NET 10`)** and **Android (`Kotlin / Jetpack Compose`)**. It monitors RAM and CPU, frees memory from other processes where the operating system allows it, and cleans temporary files, using only official operating system APIs.

> ℹ️ **Worth knowing:** Windows and Android already manage memory on their own. "Cached" or "standby" memory counts as available and is reused when needed, so freeing it rarely makes a device faster. The figures SylverOptimizer shows are real measurements; when something cannot be measured, it says so (for example, with `N/D`).

## 📦 Direct Installation (Windows x64 & Android APK)

You can download and install both versions directly from the official **GitHub Releases** page:

- 🖥️ **Windows 10 / 11 (x64):** **[Download `SylverOptimizer_Setup.exe` (latest version, self-contained installer)](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases/latest/download/SylverOptimizer_Setup.exe)**
- 📱 **Android 8.0+ (Native APK):** **[Download `SylverOptimizer_Android.apk` (latest version)](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases/latest/download/SylverOptimizer_Android.apk)**
- 📋 **[View all versions on GitHub Releases](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases)**

## ✨ Key Features

- **Real-Time Monitoring:**
  - Circular gauges and 60-second history charts for **RAM** and **CPU** on both platforms.
  - **On Windows:** breakdown of *In Use*, *Available*, *Cache / Standby* and *Commit (Pagefile)*; CPU usage via `GetSystemTimes` (`kernel32.dll`), processes, threads and handles.
  - **On Android:** readings from `ActivityManager.MemoryInfo` and `/proc/meminfo` (*In Use*, *Available*, *Kernel Cache* and *Swap / ZRAM*), cores, SoC model and battery temperature. The processor gauge shows the **average frequency** of the cores relative to their maximum, not CPU usage: since Android 8 apps cannot read real CPU usage. If the device blocks that reading, it shows `N/D`.
- **RAM Freeing:**
  - **On Windows:** trims process *Working Sets* with `EmptyWorkingSet`, or with a single kernel call (`MemoryEmptyWorkingSets`) when running as Administrator; also per process. It reports how much available memory increased, measured before and after. Trimmed pages are loaded again when a program needs them.
  - **On Android 13 and below:** asks Android to close background processes (`killBackgroundProcesses`), globally or per app, and shows the available memory gained. Closing apps forces them to start from scratch, which usually costs more CPU and battery.
  - **On Android 14 and above:** the system does not let an app close other apps' processes. Those actions are hidden; instead, each app's **Ajustes** (Settings) button opens its system page so you can force-stop it manually.
- **Standby List Purge (Windows only, Administrator):** empties the kernel standby cache with `NtSetSystemInformation`. **Not recommended**: it is Windows' disk cache and emptying it forces data to be reread from disk. It is off by default in one-click.
- **Temporary File Cleanup:**
  - **On Windows:** in `%TEMP%`, `C:\Windows\Temp` (requires Administrator) and the thumbnail cache (`thumbcache_*.db`), deletes only files **older than 7 days**. It keeps files in use and read-only files, never follows junctions or symlinks, and does not touch `C:\Windows\Prefetch`. Optionally flushes the DNS cache (`ipconfig /flushdns`).
  - **On Android:** cleans only SylverOptimizer's own cache (Android does not allow clearing other apps' caches) and offers a button to **Android's storage manager**, which can free space across the phone.
- **Recently used apps (Android):** with the *Usage Access* permission, lists the apps used in the last 12 hours and how long ago each was last used. Android does not let an app see how much RAM each app uses.
- **Auto-Optimization:** frees RAM automatically when usage exceeds a configurable threshold (**65% – 95%**, **85%** by default). After each trim it waits until RAM drops 5 points below the threshold and, if trimming does not help, lengthens the wait from 60 seconds up to 30 minutes. On Android it only exists on version 13 and below.
- **Settings & 8 Color Themes:** *Emerald Cyber*, *Arctic Ocean*, *Amethyst Neon*, *Crimson Gaming*, *Solar Amber*, *Crystal Light Mode*, *Dark Gray* and *Light Gray*, identical on both platforms. Settings are saved in `%LocalAppData%\SylverOptimizer\settings.json` (Windows) and `SharedPreferences` (Android).
- **On Windows**, the app opens only once per session (running it again brings the existing window to the front) and logs unexpected errors to `%LocalAppData%\SylverOptimizer\errors.log`.

## 🛠️ Building from Source

The project version lives in the [`VERSION`](./VERSION) file; both apps and the installer use it.

### 🖥️ Desktop Version (`windows/` — Windows / .NET 10)
```powershell
cd windows

# Build in Release mode
dotnet build SylverOptimizer.csproj --configuration Release

# Run the unit tests
dotnet test SylverOptimizer.Tests/SylverOptimizer.Tests.csproj --configuration Release

# Launch the application
dotnet run --configuration Release
```
- Quick launch shortcut: [`windows/Ejecutar_SylverOptimizer.bat`](./windows/Ejecutar_SylverOptimizer.bat)
- Rebuild the **Inno Setup 6** installer: [`windows/Crear_Instalador.bat`](./windows/Crear_Instalador.bat)

### 📱 Native Mobile Version (`android/` — Android / Kotlin + Jetpack Compose)
```powershell
cd android
.\gradlew.bat testDebugUnitTest # Unit tests
.\gradlew.bat assembleDebug     # Test APK (signed with the local debug key)
.\gradlew.bat assembleRelease   # Release APK: needs the keystore in environment variables; without it the APK is unsigned
```
- The Android project resides in [`android/`](./android) and can be opened directly in **Android Studio** (JDK 17+, Android SDK 35). The Gradle wrapper downloads Gradle 8.10.2 if needed.

## 📂 Project Structure

- [`VERSION`](./VERSION) — Single project version (the release workflow checks that it matches the tag).
- `windows/` — Native Windows 10/11 desktop application (**C# / WPF / .NET 10**):
  - `windows/Assets/app.ico` — Windows application and installer icon.
  - `windows/Installer/SylverOptimizer.iss` — Inno Setup 6 installer script (distributed via [GitHub Releases](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases)).
  - `windows/Services/` — Windows services (`NativeMethods.cs`, `SystemMonitorService.cs`, `OptimizerService.cs`, `AppSettingsService.cs`, `AutoOptimizePolicy.cs`, `ErrorLog.cs`, `SingleInstanceGuard.cs`) and their interfaces (`ServiceContracts.cs`).
  - `windows/ViewModels/DashboardViewModel.cs` — Dashboard state and logic (telemetry, actions, auto-optimization, log), with no WPF dependencies.
  - `windows/MainWindow.xaml` / `windows/MainWindow.xaml.cs` — WPF GUI for Windows 10/11: renders the ViewModel state and applies the themes.
  - `windows/SylverOptimizer.Tests/` — Unit tests (xUnit).
- `android/` — Native Android application written in **Kotlin + Jetpack Compose**:
  - `android/app/src/main/java/com/sylveroptimizer/android/services/` — Android services (`SystemMonitorService.kt`, `OptimizerService.kt`, `AppSettingsService.kt`, `AutoOptimizePolicy.kt`, `ProcMemInfo.kt`) and their interfaces (`ServiceContracts.kt`).
  - `android/app/src/main/java/com/sylveroptimizer/android/ui/` — Jetpack Compose UI with circular gauges, 60s charts and the 8 color themes (`SylverOptimizerScreen.kt`, `TelemetryWidgets.kt`); state and logic live in `SylverOptimizerViewModel.kt`.
  - `android/app/src/test/` — Unit tests (JUnit).
- [`LICENSE`](./LICENSE) — **GNU General Public License v3.0 (GPLv3)** free software license.

## 📄 License

This project is free software distributed under the terms of the **[GNU General Public License v3.0 (GPL-3.0)](./LICENSE)**.  
Copyright © 2026 **Santiago De la Mora**.
