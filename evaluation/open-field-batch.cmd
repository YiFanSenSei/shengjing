@echo off
setlocal
pushd "%~dp0.." || exit /b 1
if exist ".venv\Scripts\python.exe" (
    ".venv\Scripts\python.exe" -E -s -B -X utf8 -m evaluation.field_batch
) else (
    where py >nul 2>nul
    if errorlevel 1 (
        python -E -s -B -X utf8 -m evaluation.field_batch
    ) else (
        py -3 -E -s -B -X utf8 -m evaluation.field_batch
    )
)
set "RESULT=%ERRORLEVEL%"
popd
if not "%RESULT%"=="0" pause
exit /b %RESULT%
