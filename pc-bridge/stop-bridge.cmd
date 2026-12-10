@echo off
rem Stops the TV Remote bridge (only the node process running bridge.mjs).
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='node.exe'\" | Where-Object { $_.CommandLine -like '*bridge.mjs*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force; 'Stopped the TV Remote bridge.' }"
pause
