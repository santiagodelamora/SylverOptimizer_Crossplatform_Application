@echo off
chcp 65001 >nul
cd /d "%~dp0"

rem Versión única del proyecto: archivo VERSION en la raíz del repositorio
set "APP_VERSION="
for /f "usebackq delims=" %%v in ("..\VERSION") do set "APP_VERSION=%%v"
if not defined APP_VERSION (
    echo No se pudo leer la versión del archivo VERSION.
    pause
    exit /b 1
)

echo [1/2] Publicando SylverOptimizer %APP_VERSION% (Single-File Win-x64)...
dotnet publish -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true -o publish
if %ERRORLEVEL% NEQ 0 (
    echo Error al publicar el proyecto .NET.
    pause
    exit /b %ERRORLEVEL%
)

echo [2/2] Compilando instalador con Inno Setup 6...
set "ISCC="
if exist "%ProgramFiles(x86)%\Inno Setup 6\ISCC.exe" set "ISCC=%ProgramFiles(x86)%\Inno Setup 6\ISCC.exe"
if not defined ISCC if exist "%LOCALAPPDATA%\Programs\Inno Setup 6\ISCC.exe" set "ISCC=%LOCALAPPDATA%\Programs\Inno Setup 6\ISCC.exe"
if not defined ISCC (
    echo No se encontró Inno Setup 6. El ejecutable portable está listo en la carpeta "publish\SylverOptimizer.exe".
    pause
    exit /b 1
)

"%ISCC%" /DMyAppVersion=%APP_VERSION% "Installer\SylverOptimizer.iss"
if %ERRORLEVEL% NEQ 0 (
    echo Error al compilar el instalador con Inno Setup.
    pause
    exit /b %ERRORLEVEL%
)

echo.
echo Instalador generado correctamente en: Installer\Output\SylverOptimizer_Setup_v%APP_VERSION%.exe
pause
