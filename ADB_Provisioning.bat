@echo off
title Android Guardian - ADB Provisioning
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\adb_provisioning.ps1" %*
echo.
pause
