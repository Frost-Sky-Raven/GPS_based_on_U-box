@echo off
rem Compile, then launch the JavaFX window.
rem Example: run.cmd --file=data/demo.nmea
setlocal
set "DIR=%~dp0"
cd /d "%DIR%"
powershell -NoProfile -ExecutionPolicy Bypass -File "%DIR%build.ps1"
if errorlevel 1 exit /b 1
java "-Djavafx.cachedir=%DIR%.javafx-cache" -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 --sun-misc-unsafe-memory-access=allow --enable-native-access=javafx.graphics,javafx.web,javafx.media --enable-native-access=ALL-UNNAMED --module-path "%DIR%lib" --add-modules javafx.controls,javafx.web -cp "%DIR%out;%DIR%lib\jSerialComm-2.11.4.jar" app.Main %*
