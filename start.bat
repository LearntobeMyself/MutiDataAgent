@echo off
setlocal
cd /d "%~dp0"
echo ============================================================
echo  MutiDataAgent - one-click start for judges (Windows)
echo ============================================================
echo.
echo [1/2] Preparing environment (missing tools are auto-installed via winget)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\setup.ps1" -InstallMissing
if errorlevel 1 (
  echo.
  echo [ERROR] Environment setup failed. See the messages above.
  echo   - Install or open Docker Desktop once ^(accept its terms^).
  echo   - Missing tools are auto-installed; if winget is unavailable, install
  echo     Java 21, Maven, Node.js LTS and Python 3.11 manually, then re-run start.bat.
  echo.
  pause
  exit /b 1
)
echo.
echo [2/2] Starting services (first run may pull Docker images and take a while)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start.ps1" -InstallMissing
if errorlevel 1 (
  echo.
  echo [ERROR] Start failed. Inspect logs in .\logs\ :
  echo   ai-service.out.log / ai-service.err.log
  echo   backend.out.log    / backend.err.log
  echo   frontend.out.log   / frontend.err.log
  echo   If a port is busy ^(3306/5433/5434/6379/8000/8080/5173^), stop the other program and re-run.
  echo.
  pause
  exit /b 1
)
echo.
echo ============================================================
echo  Ready. Open the demo UI:
echo    http://127.0.0.1:5173
echo  Health check:
echo    http://127.0.0.1:8080/api/health
echo  Logs: .\logs\
echo ============================================================
pause
endlocal
