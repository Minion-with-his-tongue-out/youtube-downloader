@echo off
title YouTube Downloader Setup
color 0A
cd /d "%~dp0"

echo =========================================
echo   YouTube Downloader - System Check
echo =========================================
echo.

:: 1. Check if Python is installed
python --version >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    color 0C
    echo [ERROR] Python is not installed or not added to your system PATH.
    echo Please install Python from python.org and check "Add Python to PATH".
    pause
    exit /b
)
echo [OK] Python is installed.

:: 2. Check for FFmpeg in the current folder
if not exist "ffmpeg.exe" (
    color 0E
    echo [WARNING] ffmpeg.exe was not found in this folder!
    echo MP3 conversions and high-quality MP4 merging will FAIL.
    echo Please download FFmpeg and place the .exe right next to this script.
    echo.
    pause
    color 0A
) else (
    echo [OK] ffmpeg.exe found.
)

:: 3. The app has its own private Python (runtime) and environment (env), so it
::    never clashes with other Python tools and shows as its own app on the taskbar
::    (the Microsoft Store Python would make Windows show it as "Python").
if not exist "runtime\python.exe" (
    echo.
    echo Making the app's private copy of Python, please wait...
    for /f "delims=" %%P in ('python -c "import sys; print(sys.base_prefix)"') do robocopy "%%P" "runtime" /E /NFL /NDL /NJH /NJS /NP /XD __pycache__ test idlelib >nul
)
if not exist "env\Scripts\pythonw.exe" (
    echo Creating the app's private Python environment, please wait...
    "runtime\python.exe" -m venv env
    if %ERRORLEVEL% NEQ 0 (
        color 0C
        echo [ERROR] Could not create the environment.
        pause
        exit /b
    )
)
echo Checking yt-dlp and other packages...
"env\Scripts\python.exe" -m pip install --upgrade pip --quiet --disable-pip-version-check
"env\Scripts\python.exe" -m pip install --upgrade "yt-dlp[default,curl-cffi]" send2trash pywebview --quiet --disable-pip-version-check
if %ERRORLEVEL% NEQ 0 (
    color 0C
    echo [ERROR] Could not install yt-dlp. Check your internet connection.
    pause
    exit /b
)
echo [OK] yt-dlp is up to date.

:: 4. YouTube needs a JavaScript runtime (Deno or Node.js) for full format access
where deno >nul 2>&1
if %ERRORLEVEL% EQU 0 (
    echo [OK] Deno found.
    goto shortcut
)
where node >nul 2>&1
if %ERRORLEVEL% EQU 0 (
    echo [OK] Node.js found.
    goto shortcut
)
color 0E
echo [WARNING] No JavaScript runtime found. Some YouTube formats may be missing.
echo Install Deno from deno.com or Node.js from nodejs.org to fix this.
echo.
pause
color 0A

:shortcut
:: 5. Put a "YouTube Downloader" shortcut on the desktop (once)
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$lnk = Join-Path ([Environment]::GetFolderPath('Desktop')) 'YouTube Downloader.lnk';" ^
  "$s = (New-Object -ComObject WScript.Shell).CreateShortcut($lnk);" ^
  "$s.TargetPath = '%~dp0env\Scripts\pythonw.exe'; $s.Arguments = '\"%~dp0YouTubeDownloaderApp.pyw\"';" ^
  "$s.WorkingDirectory = '%~dp0'; $s.IconLocation = '%~dp0assets\icon.ico,0';" ^
  "$s.Description = 'YouTube Downloader'; $s.Save(); Write-Host '[OK] Desktop shortcut ready.'"

:: 6. Start the app (no console window)
echo.
echo Starting YouTube Downloader...
start "" "env\Scripts\pythonw.exe" "YouTubeDownloaderApp.pyw"
exit
