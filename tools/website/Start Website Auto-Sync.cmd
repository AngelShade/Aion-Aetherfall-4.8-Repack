@echo off
setlocal
title Aetherfall Website Vercel Auto-Sync
cd /d "%~dp0"
echo Starting Aetherfall Website auto-sync watcher...
echo Leave this window open to automatically push local website updates to Vercel.
echo.
python watch_vercel.py %*
pause
