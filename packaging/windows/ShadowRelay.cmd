@echo off
rem ShadowRelay launcher: requests administrator elevation for Wintun system VPN.
setlocal
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -Command "Start-Process -FilePath '%~dp0ShadowRelay.exe' -WorkingDirectory '%~dp0' -Verb RunAs"
endlocal
