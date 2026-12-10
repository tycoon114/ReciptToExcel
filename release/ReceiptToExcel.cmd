@echo off
setlocal
set "APP_ROOT=%~dp0"
if not exist "%APP_ROOT%runtime\bin\javaw.exe" (
  echo Missing runtime. Extract the entire ZIP before running.
  pause
  exit /b 1
)
if not exist "%APP_ROOT%app\desktop-launcher.jar" (
  echo Missing app files. Extract the entire ZIP before running.
  pause
  exit /b 1
)
start "" "%APP_ROOT%runtime\bin\javaw.exe" -Dfile.encoding=UTF-8 -jar "%APP_ROOT%app\desktop-launcher.jar" %*
exit /b %errorlevel%
