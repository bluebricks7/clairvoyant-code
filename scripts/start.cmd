@echo off
rem Double-click friendly wrapper for start.ps1. Pass auto or bypass as the first argument to change mode.
if "%~1"=="" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1"
) else (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1" -Mode %*
)
