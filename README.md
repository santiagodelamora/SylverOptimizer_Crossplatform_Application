# ⚡ SylverOptimizer — Monitor de RAM y CPU con limpieza de temporales para Windows 11 & Android

> 🌐 **Idioma / Language:** **🇪🇸 Español** | [🇺🇸 English](./README.en.md)  
> 📖 **Documentación:** **[Manual de Usuario Detallado](./MANUAL_DE_USUARIO.md)** | **[Guía de Contribución](./CONTRIBUTING.md)**

Suite de telemetría de hardware en tiempo real con versiones **100% nativas** para **Windows 10/11 (`C# / WPF / .NET 10`)** y **Android (`Kotlin / Jetpack Compose`)**. Monitorea la memoria RAM y el procesador, permite liberar memoria de otros procesos donde el sistema lo permite y limpia archivos temporales, usando solo APIs oficiales de cada sistema operativo.

> ℹ️ **Lo que conviene saber:** Windows y Android ya administran la memoria por su cuenta. La memoria "en caché" o "en espera" cuenta como disponible y se reutiliza cuando hace falta, así que liberarla rara vez acelera el equipo. Las cifras que muestra SylverOptimizer son mediciones reales; cuando algo no se puede medir, lo indica (por ejemplo, con `N/D`).

## 📦 Instalación Directa (Windows x64 & Android APK)

Puedes descargar e instalar ambas versiones directamente desde la sección oficial de **GitHub Releases**:

- 🖥️ **Windows 10 / 11 (x64):** **[Descargar `SylverOptimizer_Setup.exe` (última versión, instalador autocontenido)](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases/latest/download/SylverOptimizer_Setup.exe)**
- 📱 **Android 8.0+ (APK Nativo):** **[Descargar `SylverOptimizer_Android.apk` (última versión)](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases/latest/download/SylverOptimizer_Android.apk)**
- 📋 **[Ver todas las versiones en GitHub Releases](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases)**

## ✨ Características Principales

- **Monitoreo en Tiempo Real:**
  - Medidores circulares e historial gráfico de 60 segundos para **Memoria RAM** y **Procesador** en ambas plataformas.
  - **En Windows:** desglose de *En Uso*, *Disponible*, *Caché / Standby* y *Commit (Paginación)*; uso de CPU vía `GetSystemTimes` (`kernel32.dll`), procesos, hilos y *handles*.
  - **En Android:** lectura de `ActivityManager.MemoryInfo` y `/proc/meminfo` (*En Uso*, *Disponible*, *Caché Kernel* y *Swap / ZRAM*), núcleos, modelo del SoC y temperatura de la batería. El indicador del procesador es la **frecuencia media** de los núcleos respecto de su máximo, no el uso de CPU: desde Android 8 las apps no pueden leer el uso real. Si el dispositivo bloquea esa lectura, se muestra `N/D`.
- **Liberación de RAM:**
  - **En Windows:** recorta los *Working Sets* de los procesos con `EmptyWorkingSet`, o con una sola llamada al kernel (`MemoryEmptyWorkingSets`) cuando la app corre como Administrador; también por proceso individual. Informa cuánto subió la memoria disponible, medido antes y después. Las páginas recortadas vuelven a cargarse cuando el programa las necesita.
  - **En Android 13 o anterior:** pide a Android que cierre procesos en segundo plano (`killBackgroundProcesses`), de forma global o por app, y muestra la memoria disponible ganada. Cerrar apps las obliga a arrancar desde cero, lo que suele gastar más CPU y batería.
  - **En Android 14 o superior:** el sistema no permite que una app cierre procesos de otras. Esas acciones no aparecen; en su lugar, el botón **Ajustes** de cada app abre su página del sistema para forzar la detención a mano.
- **Purga de la Standby List (solo Windows, Administrador):** vacía la caché en espera del kernel con `NtSetSystemInformation`. **No recomendado**: es la caché de disco de Windows y vaciarla obliga a releer datos del disco. Viene desactivada en el 1-Clic.
- **Limpieza de Temporales:**
  - **En Windows:** borra en `%TEMP%`, `C:\Windows\Temp` (requiere Administrador) y la caché de miniaturas (`thumbcache_*.db`) solo archivos **con más de 7 días**. Respeta los archivos en uso y de solo lectura, no entra en junctions ni symlinks y no toca `C:\Windows\Prefetch`. Opcionalmente vacía la caché DNS (`ipconfig /flushdns`).
  - **En Android:** limpia solo la caché de SylverOptimizer (Android no permite borrar la de otras apps) y ofrece un botón al **gestor de almacenamiento de Android**, que sí puede liberar espacio del teléfono.
- **Apps usadas recientemente (Android):** con el permiso *Acceso a Uso*, lista las apps usadas en las últimas 12 horas y cuánto hace de su último uso. Android no permite ver cuánta RAM usa cada app.
- **Auto-Optimización:** libera RAM automáticamente cuando el uso supera un umbral configurable (**65% – 95%**, por defecto **85%**). Tras cada recorte espera a que la RAM baje 5 puntos del umbral y, si el recorte no sirve, alarga la espera de 60 segundos hasta 30 minutos. En Android solo existe en la versión 13 o anterior.
- **Configuración y 8 Temas de Color:** *Esmeralda Cyber*, *Océano Ártico*, *Amatista Neón*, *Carmesí Gaming*, *Solar Dorado*, *Modo Claro Cristal*, *Gris Oscuro* y *Gris Claro*, idénticos en ambas plataformas. Los ajustes se guardan en `%LocalAppData%\SylverOptimizer\settings.json` (Windows) y `SharedPreferences` (Android).
- **En Windows**, la app se abre una sola vez por sesión (una segunda ejecución trae al frente la ventana existente) y registra los errores inesperados en `%LocalAppData%\SylverOptimizer\errors.log`.

## 🛠️ Compilación desde el Código Fuente

La versión del proyecto está en el archivo [`VERSION`](./VERSION); la usan las dos apps y el instalador.

### 🖥️ Versión de Escritorio (`windows/` — Windows / .NET 10)
```powershell
cd windows

# Compilar en modo Release
dotnet build SylverOptimizer.csproj --configuration Release

# Ejecutar los tests unitarios
dotnet test SylverOptimizer.Tests/SylverOptimizer.Tests.csproj --configuration Release

# Ejecutar la aplicación
dotnet run --configuration Release
```
- Para ejecutar la app rápidamente: [`windows/Ejecutar_SylverOptimizer.bat`](./windows/Ejecutar_SylverOptimizer.bat)
- Para volver a generar el instalador con **Inno Setup 6**: [`windows/Crear_Instalador.bat`](./windows/Crear_Instalador.bat)

### 📱 Versión Móvil Nativa (`android/` — Android / Kotlin + Jetpack Compose)
```powershell
cd android
.\gradlew.bat testDebugUnitTest # Tests unitarios
.\gradlew.bat assembleDebug     # APK de prueba (firmado con la debug key local)
.\gradlew.bat assembleRelease   # APK de release: requiere el keystore en variables de entorno; sin él sale sin firmar
```
- El proyecto Android se encuentra en la carpeta [`android/`](./android) y puede abrirse directamente en **Android Studio** (JDK 17+, Android SDK 35). El Gradle wrapper descarga Gradle 8.10.2 si hace falta.

## 📂 Estructura del Proyecto

- [`VERSION`](./VERSION) — Versión única del proyecto (el workflow de release comprueba que coincida con el tag).
- `windows/` — Aplicación nativa de escritorio para Windows 10/11 (**C# / WPF / .NET 10**):
  - `windows/Assets/app.ico` — Icono de la aplicación y del instalador de Windows.
  - `windows/Installer/SylverOptimizer.iss` — Script del instalador para Inno Setup 6 (distribuido en [GitHub Releases](https://github.com/santiagodelamora/SylverOptimizer_Crossplatform_Application/releases)).
  - `windows/Services/` — Servicios de Windows (`NativeMethods.cs`, `SystemMonitorService.cs`, `OptimizerService.cs`, `AppSettingsService.cs`, `AutoOptimizePolicy.cs`, `ErrorLog.cs`, `SingleInstanceGuard.cs`) y sus interfaces (`ServiceContracts.cs`).
  - `windows/ViewModels/DashboardViewModel.cs` — Estado y lógica del panel (telemetría, acciones, auto-optimización, registro), sin dependencias de WPF.
  - `windows/MainWindow.xaml` / `windows/MainWindow.xaml.cs` — Interfaz gráfica WPF para Windows 10/11: muestra el estado del ViewModel y aplica los temas.
  - `windows/SylverOptimizer.Tests/` — Tests unitarios (xUnit).
- `android/` — Aplicación nativa para Android escrita en **Kotlin + Jetpack Compose**:
  - `android/app/src/main/java/com/sylveroptimizer/android/services/` — Servicios de Android (`SystemMonitorService.kt`, `OptimizerService.kt`, `AppSettingsService.kt`, `AutoOptimizePolicy.kt`, `ProcMemInfo.kt`) y sus interfaces (`ServiceContracts.kt`).
  - `android/app/src/main/java/com/sylveroptimizer/android/ui/` — Interfaz en Jetpack Compose con medidores circulares, gráficas de 60s y los 8 temas de color (`SylverOptimizerScreen.kt`, `TelemetryWidgets.kt`); el estado y la lógica viven en `SylverOptimizerViewModel.kt`.
  - `android/app/src/test/` — Tests unitarios (JUnit).
- [`LICENSE`](./LICENSE) — Licencia de software libre **GNU General Public License v3.0 (GPLv3)**.

## 📄 Licencia

Este proyecto es software libre y se distribuye bajo los términos de la licencia **[GNU General Public License v3.0 (GPL-3.0)](./LICENSE)**.  
Copyright © 2026 **Santiago De la Mora**.
