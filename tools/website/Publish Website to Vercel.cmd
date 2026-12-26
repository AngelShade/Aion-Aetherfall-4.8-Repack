@echo off
setlocal
cd /d "%~dp0"
python export_vercel.py --push %*
if errorlevel 1 (
    echo.
    echo Export/push failed. See error above.
    pause
    exit /b 1
)
echo.
echo Website exported and pushed to Vercel (GitHub auto-deploy triggered).
pause
