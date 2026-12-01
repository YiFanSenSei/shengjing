@echo off
setlocal
cd /d "%~dp0.."
if exist ".venv\Scripts\python.exe" (
    ".venv\Scripts\python.exe" -m evaluation.field_review
) else (
    where py >nul 2>nul
    if errorlevel 1 (
        python -m evaluation.field_review
    ) else (
        py -3 -m evaluation.field_review
    )
)
if errorlevel 1 pause
