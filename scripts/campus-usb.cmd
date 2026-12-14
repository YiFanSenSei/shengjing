@echo off
setlocal
chcp 65001 >nul
pushd "%~dp0.." || exit /b 1
if not exist ".venv\Scripts\python.exe" (
  echo 请在项目根目录配置 Python 3.11 或更高版本的 .venv 环境。
  popd
  pause
  exit /b 1
)
".venv\Scripts\python.exe" -E -s -X utf8 -m relay.phone --live-usb --provider whu
set "RESULT=%ERRORLEVEL%"
popd
pause
exit /b %RESULT%
