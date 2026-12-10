@echo off
title TV Remote bridge (for iPhone)
cd /d "%~dp0"
where node >nul 2>nul || (echo Node.js is not installed. Get it from https://nodejs.org & pause & exit /b)
node bridge.mjs
pause
