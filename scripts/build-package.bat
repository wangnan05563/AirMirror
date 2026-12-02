@echo off
setlocal
rem One-click LOCAL packaging for AirMirror (no publishing):
rem   Android APK + PC portable ZIP + unsigned PC setup EXE.
rem Logic lives in build-package.ps1; JDK candidates/range come from
rem scripts\android-tools.config.json.
rem
rem   build-package.bat                  package everything with a fresh patch
rem   build-package.bat -SkipTests       skip JVM unit tests
rem   build-package.bat -SkipPc          APK only
rem   build-package.bat -VersionPatch 20261202-001
rem
rem To publish a GitHub Release use release.ps1 (or the Chinese publish bat) instead.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build-package.ps1" %*
set "CODE=%ERRORLEVEL%"
if not "%CODE%"=="0" if not defined NO_PAUSE pause
exit /b %CODE%
