@echo off
rem Tests the phone connection without Claude: every message is echoed back.
node "%~dp0..\server\src\echo.mjs"
pause
