@echo off
title Deploy AtlasTV to TV
echo ============================================
echo   AtlasTV - Build ^& Deploy to TV (Zero-ADB)
echo ============================================
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0install-to-tv.ps1" %*
set EXITCODE=%ERRORLEVEL%
echo.
if %EXITCODE% NEQ 0 (
    echo [ERROR] Deployment failed with exit code %EXITCODE%.
) else (
    echo [OK] Finished!
)
echo.
pause
exit /b %EXITCODE%
