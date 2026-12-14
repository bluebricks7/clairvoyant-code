@echo off
rem Plays the phone from this computer, so you can check that Claude Code answers
rem before you use the real phone. Start the server first (start.cmd or echo-test.cmd).
rem   phone-sim.cmd                      chat from this window
rem   phone-sim.cmd --check              is the server up and Claude Code attached?
rem   phone-sim.cmd --photo C:\desk.jpg  every message carries that photo
node "%~dp0..\server\src\phone-sim.mjs" %*
pause
