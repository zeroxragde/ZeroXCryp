@echo off
setlocal EnableExtensions
cd /d "%~dp0"

set "MODE="
set "INVALID_ARG="
if not defined ZEROXCRYP_BACKGROUND set "ZEROXCRYP_BACKGROUND=0"
:parse_args
if "%~1"=="" goto args_done
if /i "%~1"=="--no-browser" (
  set "ZEROXCRYP_NO_BROWSER=1"
  shift
  goto parse_args
)
if /i "%~1"=="--background" (
  set "ZEROXCRYP_BACKGROUND=1"
  shift
  goto parse_args
)
if /i "%~1"=="--detach" (
  set "ZEROXCRYP_BACKGROUND=1"
  shift
  goto parse_args
)
if not defined MODE (
  set "MODE=%~1"
) else (
  set "INVALID_ARG=%~1"
)
shift
goto parse_args
:args_done

if defined INVALID_ARG goto cli_usage

if "%MODE%"=="" (
  if "%ZEROXCRYP_NONINTERACTIVE%"=="1" (
    set "MODE=start"
  ) else if "%ZEROXCRYP_BACKGROUND%"=="1" (
    set "MODE=start"
  ) else if "%ZEROXCRYP_NO_BROWSER%"=="1" (
    set "MODE=start"
  ) else (
    goto menu
  )
)

if /i "%MODE%"=="stop" goto cli_stop_check
if /i "%MODE%"=="logs" goto cli_logs_check
if /i "%MODE%"=="status" goto cli_status_check
if /i "%MODE%"=="restart" goto cli_restart
if /i "%MODE%"=="start" goto cli_start

:cli_usage
echo Uso: start-windows.bat [start^|restart^|stop^|status^|logs] [--background^|--detach] [--no-browser]
call :maybe_pause
exit /b 2

:cli_stop_check
if "%ZEROXCRYP_BACKGROUND%"=="1" goto cli_usage
goto cli_stop

:cli_logs_check
if "%ZEROXCRYP_BACKGROUND%"=="1" goto cli_usage
goto cli_logs

:cli_status_check
if "%ZEROXCRYP_BACKGROUND%"=="1" goto cli_usage
goto cli_status

:cli_start
call :do_start
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" call :maybe_pause
exit /b %RC%

:cli_restart
call :do_stop
call :do_start
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" call :maybe_pause
exit /b %RC%

:cli_stop
call :do_stop
exit /b %ERRORLEVEL%

:cli_status
call :do_status
exit /b %ERRORLEVEL%

:cli_logs
call :do_logs
exit /b %ERRORLEVEL%

:menu
set "ZEROXCRYP_INTERACTIVE_MENU=1"
set "ZEROXCRYP_BACKGROUND=0"
set "EMPTY_INPUTS=0"
:menu_loop
cls
call :load_env_vars
call :check_already_running
set "STATUS_TEXT=Detenido"
if "%ALREADY_RUNNING%"=="1" (
  set "STATUS_TEXT=Activo ^(PID %APP_PID%^)"
) else if "%PROCESS_ALIVE%"=="1" (
  set "STATUS_TEXT=Proceso activo sin respuesta /api/health ^(PID %APP_PID%^)"
) else if "%PORT_IN_USE%"=="1" (
  set "STATUS_TEXT=Puerto %APP_PORT% ocupado sin respuesta /api/health ^(PID %APP_PID%^)"
)

echo ============================================================
echo   ZeroXCryp - Panel de Control Windows
echo ============================================================
echo   Estado : %STATUS_TEXT%
echo   URL    : http://%HEALTH_HOST%:%APP_PORT%
echo   MySQL  : %MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%
echo ============================================================
echo   1. Iniciar servidor en primer plano ^(logs en vivo, Ctrl+C para volver^)
echo   2. Detener servidor
echo   3. Reiniciar servidor
echo   4. Estado del servidor y prueba de conexion MySQL
echo   5. Ver logs en vivo
echo   6. Abrir la web en el navegador
echo   7. Gestion y recuperacion de usuarios
echo   8. Aplicar/verificar esquema MySQL ^(database\schema.sql^)
echo   0. Salir
echo.
set "MENU_CHOICE="
set /p "MENU_CHOICE=Selecciona una opcion [0-8]: "

if not defined MENU_CHOICE (
  set /a EMPTY_INPUTS+=1
  if %EMPTY_INPUTS% GEQ 3 goto menu_exit
  goto menu_loop
)
set "EMPTY_INPUTS=0"

setlocal EnableDelayedExpansion
set "CHOICE=!MENU_CHOICE!"
set "CHOICE=!CHOICE: =!"
set "TARGET="
if "!CHOICE!"=="1" set "TARGET=menu_start"
if "!CHOICE!"=="2" set "TARGET=menu_stop"
if "!CHOICE!"=="3" set "TARGET=menu_restart"
if "!CHOICE!"=="4" set "TARGET=menu_status"
if "!CHOICE!"=="5" set "TARGET=menu_logs"
if "!CHOICE!"=="6" set "TARGET=menu_browser"
if "!CHOICE!"=="7" set "TARGET=menu_admin"
if "!CHOICE!"=="8" set "TARGET=menu_schema"
if "!CHOICE!"=="0" set "TARGET=menu_exit"
endlocal & set "MENU_TARGET=%TARGET%"

if defined MENU_TARGET goto %MENU_TARGET%

echo Opcion no valida.
call :menu_pause
goto menu_loop

:menu_start
echo.
call :do_start_foreground
echo.
call :menu_pause
goto menu_loop

:menu_stop
echo.
call :do_stop
echo.
call :menu_pause
goto menu_loop

:menu_restart
echo.
call :do_stop
call :do_start_foreground
echo.
call :menu_pause
goto menu_loop

:menu_status
echo.
call :do_status
echo.
call :ensure_env
if not errorlevel 1 (
  call :ensure_venv
  if not errorlevel 1 (
    ".venv\Scripts\python.exe" scripts\admin_cli.py --check-db
  )
)
echo.
call :menu_pause
goto menu_loop

:menu_logs
echo.
call :do_logs
echo.
call :menu_pause
goto menu_loop

:menu_browser
echo.
call :load_env_vars
call :check_already_running
if "%ALREADY_RUNNING%"=="1" (
  echo Abriendo http://%HEALTH_HOST%:%APP_PORT% ...
  start "" "http://%HEALTH_HOST%:%APP_PORT%"
) else (
  echo El servidor no esta respondiendo en http://%HEALTH_HOST%:%APP_PORT%.
  echo Inicia primero con la opcion 1.
)
echo.
call :menu_pause
goto menu_loop

:menu_admin
echo.
call :ensure_env
if errorlevel 1 (
  call :menu_pause
  goto menu_loop
)
call :ensure_venv
if errorlevel 1 (
  call :menu_pause
  goto menu_loop
)
".venv\Scripts\python.exe" scripts\admin_cli.py
echo.
call :menu_pause
goto menu_loop

:menu_schema
echo.
call :ensure_env
if errorlevel 1 (
  call :menu_pause
  goto menu_loop
)
call :ensure_venv
if errorlevel 1 (
  call :menu_pause
  goto menu_loop
)
".venv\Scripts\python.exe" scripts\admin_cli.py --apply-schema
echo.
call :menu_pause
goto menu_loop

:menu_exit
call :load_env_vars
call :check_already_running
if "%ALREADY_RUNNING%"=="1" (
  call :do_stop
  exit /b 0
)
if "%PROCESS_ALIVE%"=="1" (
  call :do_stop
  exit /b 0
)
if "%PORT_IN_USE%"=="1" (
  call :do_stop
  exit /b 0
)
exit /b 0

:do_start
if "%ZEROXCRYP_BACKGROUND%"=="1" goto do_start_background
goto do_start_foreground

:do_start_foreground
call :ensure_env
if errorlevel 1 exit /b 1

call :load_env_vars
call :check_already_running
if "%ALREADY_RUNNING%"=="1" (
  echo ZeroXCryp ya esta en ejecucion ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%
  if not "%ZEROXCRYP_NO_BROWSER%"=="1" start "" "http://%HEALTH_HOST%:%APP_PORT%"
  exit /b 0
)
if "%PROCESS_ALIVE%"=="1" (
  echo Ya existe una instancia activa de ZeroXCryp ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%. No se iniciara una segunda instancia.
  exit /b 0
)
if "%PORT_IN_USE%"=="1" (
  echo El puerto %APP_PORT% ya esta en uso ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%. No se iniciara una segunda instancia.
  exit /b 0
)

call :ensure_venv
if errorlevel 1 exit /b 1

if not exist "data" mkdir "data"

echo Iniciando ZeroXCryp en primer plano ^(%APP_HOST%:%APP_PORT%^). Pulsa Ctrl+C para detener y volver.
echo URL   : http://%HEALTH_HOST%:%APP_PORT%
echo MySQL : %MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%
echo ------------------------------------------------------------
powershell.exe -InputFormat None -NoProfile -Command "$py=(Resolve-Path '.venv\Scripts\python.exe').Path; $wd=(Get-Location).Path; $env:ZEROXCRYP_PARENT_PID=''; $p=Start-Process -FilePath $py -ArgumentList '-m','uvicorn','api.main:app','--host',$env:APP_HOST,'--port',$env:APP_PORT -WorkingDirectory $wd -NoNewWindow -PassThru; $null=$p.Handle; [IO.File]::WriteAllText('data\zeroxcryp.pid', [string]$p.Id, [Text.Encoding]::ASCII); try { $p.WaitForExit(); exit $p.ExitCode } finally { if (-not $p.HasExited) { try { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } catch {} }; if (Test-Path 'data\zeroxcryp.pid') { Remove-Item 'data\zeroxcryp.pid' -Force -ErrorAction SilentlyContinue } }"
set "FG_RC=%ERRORLEVEL%"
if exist "data\zeroxcryp.pid" del /f /q "data\zeroxcryp.pid" >nul 2>nul
echo.
echo ------------------------------------------------------------
if "%ZEROXCRYP_INTERACTIVE_MENU%"=="1" (
  echo Servidor detenido. Volviendo al menu...
  exit /b 0
)
if "%FG_RC%"=="0" (
  echo ZeroXCryp detenido limpiamente.
  exit /b 0
)
if "%FG_RC%"=="-1073741510" (
  echo ZeroXCryp detenido limpiamente.
  exit /b 0
)
if "%FG_RC%"=="3221225786" (
  echo ZeroXCryp detenido limpiamente.
  exit /b 0
)
exit /b %FG_RC%

:do_start_background
call :ensure_env
if errorlevel 1 exit /b 1

call :load_env_vars
call :check_already_running
if "%ALREADY_RUNNING%"=="1" (
  echo ZeroXCryp ya esta en ejecucion ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%
  if not "%ZEROXCRYP_NO_BROWSER%"=="1" start "" "http://%HEALTH_HOST%:%APP_PORT%"
  exit /b 0
)
if "%PROCESS_ALIVE%"=="1" (
  echo Ya existe una instancia activa de ZeroXCryp ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%. No se iniciara una segunda instancia.
  exit /b 0
)
if "%PORT_IN_USE%"=="1" (
  echo El puerto %APP_PORT% ya esta en uso ^(PID %APP_PID%^) en http://%HEALTH_HOST%:%APP_PORT%. No se iniciara una segunda instancia.
  exit /b 0
)

call :ensure_venv
if errorlevel 1 exit /b 1

if not exist "data" mkdir "data"

echo Iniciando ZeroXCryp en segundo plano ^(--background, MySQL en %MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%^) en http://%HEALTH_HOST%:%APP_PORT% ...
powershell.exe -InputFormat None -NoProfile -Command "$py=(Resolve-Path '.venv\Scripts\python.exe').Path; $wd=(Get-Location).Path; $env:ZEROXCRYP_PARENT_PID=''; $p=Start-Process -FilePath $py -ArgumentList '-m','uvicorn','api.main:app','--host',$env:APP_HOST,'--port',$env:APP_PORT -WorkingDirectory $wd -WindowStyle Hidden -RedirectStandardOutput 'data\zeroxcryp.out.log' -RedirectStandardError 'data\zeroxcryp.log' -PassThru; [IO.File]::WriteAllText('data\zeroxcryp.pid', [string]$p.Id, [Text.Encoding]::ASCII)"
if errorlevel 1 (
  echo No pude iniciar el servidor Python de ZeroXCryp.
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
if exist "data\zeroxcryp.log" powershell.exe -InputFormat None -NoProfile -Command "Get-Content 'data\zeroxcryp.log' -Tail 30"
if exist "data\zeroxcryp.pid" del /f /q "data\zeroxcryp.pid" >nul 2>nul
exit /b 1

:not_ready
if "%LAST_HTTP%"=="503" (
  echo La API arranco en http://%HEALTH_HOST%:%APP_PORT%, pero no pudo conectar con MySQL ^(%MYSQL_HOST%:%MYSQL_PORT%/%MYSQL_DATABASE%^).
  echo Verifica que el servicio MySQL este activo, que database\schema.sql haya sido aplicado y revisa MYSQL_HOST/MYSQL_PORT/MYSQL_USER/MYSQL_PASSWORD en .env.
) else (
  echo La API no respondio a tiempo. Revisa los registros con: start-windows.bat logs
)
exit /b 1

:do_status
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

:do_logs
if not exist "data\zeroxcryp.log" (
  echo Todavia no existe data\zeroxcryp.log. Inicia primero con: start-windows.bat
  exit /b 1
)
powershell.exe -InputFormat None -NoProfile -Command "Get-Content 'data\zeroxcryp.log' -Tail 50 -Wait"
exit /b %ERRORLEVEL%

:do_stop
call :load_env_vars
set "STOPPED_ANY=0"
if not exist "data\zeroxcryp.pid" goto stop_check_port
set "STOP_PID="
set /p STOP_PID=<"data\zeroxcryp.pid"
if not defined STOP_PID goto stop_del_pid
tasklist /FI "PID eq %STOP_PID%" 2>nul | findstr /R "\<%STOP_PID%\>" >nul
if not errorlevel 1 (
  taskkill /PID %STOP_PID% /T /F >nul 2>nul
  echo ZeroXCryp detenido ^(PID %STOP_PID%^).
  set "STOPPED_ANY=1"
) else (
  echo El proceso registrado ^(PID %STOP_PID%^) ya no estaba activo.
)
:stop_del_pid
del /f /q "data\zeroxcryp.pid" >nul 2>nul

:stop_check_port
for /f "usebackq delims=" %%P in (`powershell.exe -InputFormat None -NoProfile -Command "$pids = Get-NetTCPConnection -LocalPort %APP_PORT% -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique; if ($pids) { $pids }" 2^>nul`) do (
  taskkill /PID %%P /T /F >nul 2>nul
  echo Listener en puerto %APP_PORT% detenido ^(PID %%P^).
  set "STOPPED_ANY=1"
)

for /f "usebackq delims=" %%P in (`powershell.exe -InputFormat None -NoProfile -Command "$procs = Get-CimInstance Win32_Process -Filter \"Name like 'python%%.exe'\" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -and $_.CommandLine -match 'uvicorn' -and $_.CommandLine -match 'api\.main:app' }; if ($procs) { $procs | Select-Object -ExpandProperty ProcessId }" 2^>nul`) do (
  taskkill /PID %%P /T /F >nul 2>nul
  echo Proceso ZeroXCryp detenido ^(PID %%P^).
  set "STOPPED_ANY=1"
)

if exist "data\zeroxcryp.pid" del /f /q "data\zeroxcryp.pid" >nul 2>nul

set "REMAINING_CHECK="
for /f "usebackq delims=" %%R in (`powershell.exe -InputFormat None -NoProfile -Command "$listen = Get-NetTCPConnection -LocalPort %APP_PORT% -State Listen -ErrorAction SilentlyContinue; $procs = Get-CimInstance Win32_Process -Filter \"Name like 'python%%.exe'\" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -and $_.CommandLine -match 'uvicorn' -and $_.CommandLine -match 'api\.main:app' }; if ($listen -or $procs) { 'STILL_RUNNING' }" 2^>nul`) do set "REMAINING_CHECK=%%R"

if "%REMAINING_CHECK%"=="STILL_RUNNING" (
  echo Advertencia: aun quedan procesos o listeners de ZeroXCryp activos en el puerto %APP_PORT%.
  exit /b 1
)
if "%STOPPED_ANY%"=="0" echo ZeroXCryp no esta en ejecucion.
exit /b 0

:ensure_env
if not exist ".env" (
  echo Creando .env para Windows ^(API nativa Python + MySQL compartido^)...
  powershell.exe -InputFormat None -NoProfile -Command "$rng=[Security.Cryptography.RandomNumberGenerator]::Create(); $b=New-Object byte[] 48; $rng.GetBytes($b); $jwt=[Convert]::ToBase64String($b).TrimEnd('=').Replace('+','-').Replace('/','_'); [IO.File]::WriteAllLines('.env', @('MYSQL_HOST=127.0.0.1', 'MYSQL_PORT=3306', 'MYSQL_DATABASE=zeroxcryp', 'MYSQL_USER=zeroxcryp_app', 'MYSQL_PASSWORD=replace-with-your-mysql-password', ('JWT_SECRET=' + $jwt), 'APP_HOST=127.0.0.1', 'APP_PORT=8000'), [Text.Encoding]::ASCII); $rng.Dispose()"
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
set "PORT_IN_USE=0"
set "APP_PID="
set "PORT_PID="

if not exist "data\zeroxcryp.pid" goto check_port_listen
set /p APP_PID=<"data\zeroxcryp.pid"
if not defined APP_PID goto check_port_listen
tasklist /FI "PID eq %APP_PID%" 2>nul | findstr /R "\<%APP_PID%\>" >nul
if not errorlevel 1 (
  set "PROCESS_ALIVE=1"
) else (
  set "APP_PID="
)

:check_port_listen
for /f "usebackq delims=" %%P in (`powershell.exe -InputFormat None -NoProfile -Command "$c = Get-NetTCPConnection -LocalPort %APP_PORT% -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1; if ($c) { $c.OwningProcess }" 2^>nul`) do set "PORT_PID=%%P"
if defined PORT_PID set "PORT_IN_USE=1"

if "%PROCESS_ALIVE%"=="0" if "%PORT_IN_USE%"=="0" (
  if exist "data\zeroxcryp.pid" del /f /q "data\zeroxcryp.pid" >nul 2>nul
  exit /b 0
)

if "%PROCESS_ALIVE%"=="0" if "%PORT_IN_USE%"=="1" (
  if exist "data\zeroxcryp.pid" del /f /q "data\zeroxcryp.pid" >nul 2>nul
  set "APP_PID=%PORT_PID%"
)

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

:menu_pause
if "%ZEROXCRYP_NONINTERACTIVE%"=="1" exit /b 0
set "_PAUSE_INPUT="
set /p "_PAUSE_INPUT=Presiona Enter para continuar... "
exit /b 0

:maybe_pause
if "%ZEROXCRYP_NONINTERACTIVE%"=="1" exit /b 0
echo %CMDCMDLINE% | findstr /i /c:"/c" >nul
if not errorlevel 1 pause
exit /b 0
