@echo off
setlocal EnableExtensions
cd /d "%~dp0"

set "MODE=%~1"
set "EXTRA_ARG=%~2"
if "%MODE%"=="" set "MODE=start"
if /i "%MODE%"=="--no-browser" (
  set "MODE=start"
  set "ZEROXCRYP_NO_BROWSER=1"
)
if /i "%EXTRA_ARG%"=="--no-browser" set "ZEROXCRYP_NO_BROWSER=1"

if /i "%MODE%"=="stop" goto stop
if /i "%MODE%"=="logs" goto logs
if /i "%MODE%"=="status" goto status
if /i "%MODE%"=="restart" goto restart
if /i not "%MODE%"=="start" (
  echo Uso: start-windows.bat [start^|restart^|stop^|status^|logs] [--no-browser]
  call :maybe_pause
  exit /b 2
)

:start
call :ensure_env
if errorlevel 1 (
  call :maybe_pause
  exit /b 1
)

call :load_env_vars
call :check_already_running
if "%ALREADY_RUNNING%"=="1" (
  echo ZeroXCryp ya esta en ejecucion en http://%HEALTH_HOST%:%APP_PORT%
  if not "%ZEROXCRYP_NO_BROWSER%"=="1" start "" "http://%HEALTH_HOST%:%APP_PORT%"
  exit /b 0
)

call :ensure_venv
if errorlevel 1 (
  call :maybe_pause
  exit /b 1
)

if not exist "data" mkdir "data"

echo Iniciando ZeroXCryp de forma nativa ^(MySQL en %MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%^) en http://%HEALTH_HOST%:%APP_PORT% ...
powershell.exe -NoProfile -Command "$py=(Resolve-Path '.venv\Scripts\python.exe').Path; $wd=(Get-Location).Path; $p=Start-Process -FilePath $py -ArgumentList '-m','uvicorn','api.main:app','--host',$env:APP_HOST,'--port',$env:APP_PORT -WorkingDirectory $wd -WindowStyle Hidden -RedirectStandardOutput 'data\zeroxcryp.out.log' -RedirectStandardError 'data\zeroxcryp.log' -PassThru; [IO.File]::WriteAllText('data\zeroxcryp.pid', [string]$p.Id, [Text.Encoding]::ASCII)"
if errorlevel 1 (
  echo No pude iniciar el servidor Python de ZeroXCryp.
  call :maybe_pause
  exit /b 1
)

set "APP_PID="
if exist "data\zeroxcryp.pid" set /p APP_PID=<"data\zeroxcryp.pid"

echo Esperando a que la API y la conexion a MySQL esten listas...
set /a ATTEMPT=0
set "LAST_HTTP=000"
:wait_health
set "LAST_HTTP=000"
for /f "usebackq delims=" %%H in (`curl.exe --silent --output nul --write-out "%%{http_code}" "http://%HEALTH_HOST%:%APP_PORT%/api/health" 2^>nul`) do set "LAST_HTTP=%%H"
if "%LAST_HTTP%"=="200" goto ready
if defined APP_PID (
  tasklist /FI "PID eq %APP_PID%" 2>nul | findstr /R "\<%APP_PID%\>" >nul
  if errorlevel 1 goto crashed
)
set /a ATTEMPT+=1
if %ATTEMPT% GEQ 15 goto not_ready
ping -n 2 127.0.0.1 >nul
goto wait_health

:ready
echo ZeroXCryp esta listo en http://%HEALTH_HOST%:%APP_PORT%
if not "%ZEROXCRYP_NO_BROWSER%"=="1" start "" "http://%HEALTH_HOST%:%APP_PORT%"
exit /b 0

:crashed
echo El servidor se detuvo inesperadamente durante el arranque. Ultimas lineas del registro:
if exist "data\zeroxcryp.log" powershell.exe -NoProfile -Command "Get-Content 'data\zeroxcryp.log' -Tail 30"
if exist "data\zeroxcryp.pid" del /f /q "data\zeroxcryp.pid" >nul 2>nul
call :maybe_pause
exit /b 1

:not_ready
if "%LAST_HTTP%"=="503" (
  echo La API arranco en http://%HEALTH_HOST%:%APP_PORT%, pero no pudo conectar con MySQL ^(%MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%^).
  echo Verifica que el servicio MySQL este activo, que database\schema.sql haya sido aplicado y revisa MYSQL_HOST/MYSQL_PORT/MYSQL_USER/MYSQL_PASSWORD en .env.
) else (
  echo La API no respondio a tiempo. Revisa los registros con: start-windows.bat logs
)
call :maybe_pause
exit /b 1

:restart
call :do_stop
goto start

:stop
call :do_stop
exit /b %ERRORLEVEL%

:status
call :load_env_vars
call :check_already_running
if "%ALREADY_RUNNING%"=="1" (
  echo ZeroXCryp esta activo ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%
  curl.exe --silent "http://%HEALTH_HOST%:%APP_PORT%/api/health"
  echo.
  exit /b 0
)
if "%PROCESS_ALIVE%"=="1" (
  echo ZeroXCryp esta ejecutandose ^(PID %APP_PID%^), pero /api/health no responde 200 ^(revisa la conexion a MySQL en %MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%^).
  curl.exe --silent "http://%HEALTH_HOST%:%APP_PORT%/api/health"
  echo.
  exit /b 1
)
echo ZeroXCryp no esta en ejecucion.
exit /b 1

:logs
if not exist "data\zeroxcryp.log" (
  echo Todavia no existe data\zeroxcryp.log. Inicia primero con: start-windows.bat
  exit /b 1
)
powershell.exe -NoProfile -Command "Get-Content 'data\zeroxcryp.log' -Tail 50 -Wait"
exit /b %ERRORLEVEL%

:do_stop
if not exist "data\zeroxcryp.pid" (
  echo ZeroXCryp no esta en ejecucion ^(no existe data\zeroxcryp.pid^).
  exit /b 0
)
set "STOP_PID="
set /p STOP_PID=<"data\zeroxcryp.pid"
if defined STOP_PID (
  tasklist /FI "PID eq %STOP_PID%" 2>nul | findstr /R "\<%STOP_PID%\>" >nul
  if not errorlevel 1 (
    taskkill /PID %STOP_PID% /T /F >nul 2>nul
    echo ZeroXCryp detenido ^(PID %STOP_PID%^).
  ) else (
    echo El proceso registrado ^(PID %STOP_PID%^) ya no estaba activo.
  )
)
del /f /q "data\zeroxcryp.pid" >nul 2>nul
exit /b 0

:ensure_env
if not exist ".env" (
  echo Creando .env para Windows ^(API nativa Python + MySQL compartido^)...
  powershell.exe -NoProfile -Command "$rng=[Security.Cryptography.RandomNumberGenerator]::Create(); $b=New-Object byte[] 48; $rng.GetBytes($b); $jwt=[Convert]::ToBase64String($b).TrimEnd('=').Replace('+','-').Replace('/','_'); [IO.File]::WriteAllLines('.env', @('MYSQL_HOST=127.0.0.1', 'MYSQL_PORT=3306', 'MYSQL_DATABASE=zeroxcryp', 'MYSQL_USER=zeroxcryp_app', 'MYSQL_PASSWORD=replace-with-your-mysql-password', ('JWT_SECRET=' + $jwt), 'APP_HOST=127.0.0.1', 'APP_PORT=8000'), [Text.Encoding]::ASCII); $rng.Dispose()"
  if errorlevel 1 (
    echo No pude crear .env. Revisa que PowerShell este disponible.
    exit /b 1
  )
  echo .env creado con un JWT_SECRET aleatorio. Configura MYSQL_HOST, MYSQL_USER y MYSQL_PASSWORD en .env y vuelve a ejecutar start-windows.bat.
  exit /b 1
)
findstr /i /c:"replace-with" .env >nul
if not errorlevel 1 (
  echo .env contiene valores de ejemplo. Configura tus credenciales reales de MySQL y JWT_SECRET en .env antes de continuar.
  exit /b 1
)
findstr /b /i "MYSQL_PASSWORD=" .env >nul
if errorlevel 1 (
  echo .env no contiene configuracion de MySQL ^(MYSQL_HOST, MYSQL_USER, MYSQL_PASSWORD^). Actualiza .env usando .env.example antes de continuar.
  exit /b 1
)
exit /b 0

:load_env_vars
set "APP_HOST=127.0.0.1"
set "APP_PORT=8000"
set "MYSQL_HOST=127.0.0.1"
set "MYSQL_PORT=3306"
set "MYSQL_DATABASE=zeroxcryp"
if exist ".env" (
  for /f "usebackq tokens=1,* delims==" %%A in (".env") do (
    if /i "%%A"=="APP_HOST" if not "%%B"=="" set "APP_HOST=%%B"
    if /i "%%A"=="APP_PORT" if not "%%B"=="" set "APP_PORT=%%B"
    if /i "%%A"=="MYSQL_HOST" if not "%%B"=="" set "MYSQL_HOST=%%B"
    if /i "%%A"=="MYSQL_PORT" if not "%%B"=="" set "MYSQL_PORT=%%B"
    if /i "%%A"=="MYSQL_DATABASE" if not "%%B"=="" set "MYSQL_DATABASE=%%B"
  )
)
set "HEALTH_HOST=%APP_HOST%"
if "%HEALTH_HOST%"=="0.0.0.0" set "HEALTH_HOST=127.0.0.1"
exit /b 0

:check_already_running
set "ALREADY_RUNNING=0"
set "PROCESS_ALIVE=0"
set "APP_PID="
if not exist "data\zeroxcryp.pid" exit /b 0
set /p APP_PID=<"data\zeroxcryp.pid"
if not defined APP_PID exit /b 0
tasklist /FI "PID eq %APP_PID%" 2>nul | findstr /R "\<%APP_PID%\>" >nul
if errorlevel 1 (
  del /f /q "data\zeroxcryp.pid" >nul 2>nul
  exit /b 0
)
set "PROCESS_ALIVE=1"
curl.exe --fail --silent "http://%HEALTH_HOST%:%APP_PORT%/api/health" >nul 2>nul
if not errorlevel 1 set "ALREADY_RUNNING=1"
exit /b 0

:ensure_venv
call :add_venv_dll_paths
if exist ".venv\Scripts\python.exe" (
  ".venv\Scripts\python.exe" -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul
  if not errorlevel 1 goto check_deps
)

call :find_python
if not defined BASE_PY (
  echo No encontre Python 3.10 o superior en Windows.
  echo Instala Python desde https://www.python.org/downloads/ o con: winget install Python.Python.3.12
  echo Luego vuelve a ejecutar start-windows.bat.
  exit /b 1
)

echo Creando entorno virtual .venv con %BASE_PY% ...
"%BASE_PY%" -m venv .venv
if errorlevel 1 (
  echo No pude crear el entorno virtual .venv.
  exit /b 1
)
call :add_venv_dll_paths

:check_deps
".venv\Scripts\python.exe" -c "import fastapi, uvicorn, mysql.connector, argon2, jose, email_validator" >nul 2>nul
if errorlevel 1 (
  echo Instalando dependencias nativas de Windows ^(incluyendo mysql-connector-python^) en .venv ...
  ".venv\Scripts\python.exe" -m pip install -r api\requirements-windows.txt
  if errorlevel 1 (
    echo Fallo la instalacion de dependencias Python. Revisa tu conexion a internet o version de Python.
    exit /b 1
  )
)
exit /b 0

:find_python
set "BASE_PY="
for /f "usebackq delims=" %%I in (`py -3 -c "import sys; print(sys.executable) if sys.version_info >= (3, 10) else sys.exit(1)" 2^>nul`) do if not defined BASE_PY set "BASE_PY=%%I"
if defined BASE_PY goto found_python
for /f "usebackq delims=" %%I in (`python -c "import sys; print(sys.executable) if sys.version_info >= (3, 10) else sys.exit(1)" 2^>nul`) do if not defined BASE_PY set "BASE_PY=%%I"
if defined BASE_PY goto found_python
if defined CONDA_PREFIX if exist "%CONDA_PREFIX%\python.exe" (
  "%CONDA_PREFIX%\python.exe" -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul
  if not errorlevel 1 set "BASE_PY=%CONDA_PREFIX%\python.exe"
)
if defined BASE_PY goto found_python
for /f "usebackq delims=" %%I in (`conda run -n base python -c "import sys; print(sys.executable) if sys.version_info >= (3, 10) else sys.exit(1)" 2^>nul`) do if not defined BASE_PY set "BASE_PY=%%I"
if defined BASE_PY goto found_python
for %%D in ("%USERPROFILE%\miniconda3\python.exe" "%USERPROFILE%\anaconda3\python.exe" "%USERPROFILE%\miniforge3\python.exe" "%LOCALAPPDATA%\miniconda3\python.exe" "%LOCALAPPDATA%\anaconda3\python.exe" "C:\ProgramData\miniconda3\python.exe" "C:\ProgramData\anaconda3\python.exe") do (
  if not defined BASE_PY if exist "%%~D" (
    "%%~D" -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul
    if not errorlevel 1 set "BASE_PY=%%~D"
  )
)
if not defined BASE_PY (
  for /d %%P in ("%LOCALAPPDATA%\Programs\Python\Python3*") do (
    if not defined BASE_PY if exist "%%~P\python.exe" (
      "%%~P\python.exe" -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul
      if not errorlevel 1 set "BASE_PY=%%~P\python.exe"
    )
  )
)
:found_python
if defined BASE_PY (
  for %%F in ("%BASE_PY%") do (
    if exist "%%~dpFLibrary\bin" set "PATH=%%~dpFLibrary\bin;%%~dpFDLLs;%PATH%"
  )
)
exit /b 0

:add_venv_dll_paths
if exist ".venv\pyvenv.cfg" (
  for /f "usebackq tokens=1,* delims==" %%A in (".venv\pyvenv.cfg") do (
    if /i "%%A"=="home " (
      for /f "tokens=* delims= " %%H in ("%%B") do (
        if exist "%%H\Library\bin" set "PATH=%%H\Library\bin;%%H\DLLs;%PATH%"
      )
    )
    if /i "%%A"=="home" (
      for /f "tokens=* delims= " %%H in ("%%B") do (
        if exist "%%H\Library\bin" set "PATH=%%H\Library\bin;%%H\DLLs;%PATH%"
      )
    )
  )
)
exit /b 0

:maybe_pause
if "%ZEROXCRYP_NONINTERACTIVE%"=="1" exit /b 0
echo %CMDCMDLINE% | findstr /i /c:"/c" >nul
if not errorlevel 1 pause
exit /b 0
