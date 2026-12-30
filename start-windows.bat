@echo off
setlocal EnableExtensions
cd /d "%~dp0"

set "MODE=%~1"
if "%MODE%"=="" set "MODE=start"

where docker >nul 2>nul
if errorlevel 1 (
  echo No encontre Docker. Instala e inicia Docker Desktop y vuelve a ejecutar este archivo.
  pause
  exit /b 1
)

if /i "%MODE%"=="stop" goto stop
if /i "%MODE%"=="logs" goto logs
if /i not "%MODE%"=="start" if /i not "%MODE%"=="restart" (
  echo Uso: start-windows.bat [start^|restart^|logs^|stop]
  pause
  exit /b 2
)

if not exist ".env" goto create_env
goto check_env

:create_env
echo Creando .env con secretos aleatorios...
powershell.exe -NoProfile -Command "$rng=[Security.Cryptography.RandomNumberGenerator]::Create(); $make={param($n) $b=New-Object byte[] $n; $rng.GetBytes($b); [Convert]::ToBase64String($b).TrimEnd('=').Replace('+','-').Replace('/','_')}; $root=& $make 40; $app=& $make 40; $jwt=& $make 48; [IO.File]::WriteAllLines('.env', @('MYSQL_ROOT_PASSWORD='+$root, 'MYSQL_PASSWORD='+$app, 'JWT_SECRET='+$jwt, 'APP_PORT=8000'), [Text.Encoding]::ASCII); $rng.Dispose()"
if errorlevel 1 (
  echo No pude crear .env. Revisa que PowerShell este disponible.
  pause
  exit /b 1
)
echo .env creado. Conserva ese archivo: contiene las claves de la base de datos.

:check_env
findstr /i /c:"replace-with" .env >nul
if not errorlevel 1 (
  echo .env contiene valores de ejemplo. Cambialos por secretos propios antes de continuar.
  pause
  exit /b 1
)

docker compose up --build -d
if errorlevel 1 (
  echo Docker no pudo iniciar ZeroXCryp. Revisa Docker Desktop y vuelve a intentar.
  pause
  exit /b 1
)

echo Esperando a que MySQL y la API esten listos...
set /a ATTEMPT=0
:wait_health
curl.exe --fail --silent http://localhost:8000/api/health >nul 2>nul
if not errorlevel 1 goto ready
set /a ATTEMPT+=1
if %ATTEMPT% GEQ 60 goto not_ready
timeout /t 2 /nobreak >nul
goto wait_health

:ready
echo ZeroXCryp esta listo. Abriendo http://localhost:8000
start "" "http://localhost:8000"
exit /b 0

:not_ready
echo La API no respondio. Mira los registros con: start-windows.bat logs
pause
exit /b 1

:stop
docker compose down
exit /b %ERRORLEVEL%

:logs
docker compose logs -f app mysql
exit /b %ERRORLEVEL%
