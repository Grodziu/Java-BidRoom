@echo off
title BidRoom - Serwer (zamknij okno lub nacisnij Q, aby zatrzymac)
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0scripts\launch.ps1" -Action Server -Interactive
if errorlevel 1 pause
