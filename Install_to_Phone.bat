@echo off
title Android Guardian - Build and Install to Phone
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\install_to_phone.ps1" %*
echo.
pause
