@echo off
rem Joins the two parts back into the Windows installer (GitHub does not take files over 100 MB).
cd /d "%~dp0"
copy /b "Ghosttunes-Setup-3.0.0.exe.part0" + "Ghosttunes-Setup-3.0.0.exe.part1" "Ghosttunes-Setup-3.0.0.exe"
echo.
echo Done: Ghosttunes-Setup-3.0.0.exe - double-click it to install.
pause
