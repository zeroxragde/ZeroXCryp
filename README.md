# ZeroXCryp · notas y accesos

ZeroXCryp usa una arquitectura compartida: panel web y APK Android se conectan a una API de Python que guarda registros cifrados en MySQL (compartido entre Windows y Linux). En Windows la API se ejecuta de forma nativa sin Docker; Docker se utiliza únicamente en Linux. La clave de cifrado se deriva dentro del navegador/dispositivo y no se envía a la API.

## Datos y cifrado

- El correo y la contraseña de cuenta sirven para autenticación. La API guarda la contraseña de cuenta como hash Argon2id.
- La clave de cifrado es una frase distinta. El cliente deriva una clave AES-256-GCM con PBKDF2-HMAC-SHA256 y una sal aleatoria de cuenta. Un verificador cifrado permite detectar una clave incorrecta incluso cuando la bóveda aún está vacía. Cada nota/acceso recibe un nonce AES-GCM nuevo.
- MySQL guarda tipo, color, nonce y texto cifrado. Títulos, notas, URLs, nombres de usuario y contraseñas quedan dentro del contenido cifrado.
- La clave de cifrado solo vive en memoria mientras el usuario está conectado. Al cerrar sesión o recargar el panel hay que volver a introducirla.
- Si se pierde la clave de cifrado, no hay recuperación del contenido. No existe recuperación de cuenta por correo en esta versión.
- Al mostrar un favicon de dominio, el navegador carga el icono sugerido de Google Favicon Service, por lo que Google recibe el dominio de esa tarjeta. Las tarjetas conservan color e inicial si no hay URL.

## Ejecutar el servidor

En desarrollo puedes abrir `http://localhost:8000` en la misma computadora; los navegadores consideran `localhost` un contexto seguro para WebCrypto. Para usar la APK o acceder desde otra computadora, configura HTTPS con un proxy como Caddy o Nginx.

### Windows (nativo, sin Docker, conectado a MySQL)

Windows ejecuta la API de ZeroXCryp de forma nativa usando Python 3.10+ y un entorno virtual local `.venv` (sin Docker), conectándose a la misma base de datos MySQL (`database/schema.sql`) que Linux. Al primer arranque el script crea `.env` con un `JWT_SECRET` aleatorio y la configuración base de MySQL (`MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD`); una vez configuradas las credenciales de tu instancia MySQL, instala `api/requirements-windows.txt`, arranca la API en segundo plano, valida `/api/health` contra MySQL y abre el panel en `http://127.0.0.1:8000`.

```bat
start-windows.bat
```

Comandos disponibles en Windows:

- `start-windows.bat` o `start-windows.bat start`: inicia el servicio nativo y abre el navegador (`--no-browser` evita abrirlo).
- `start-windows.bat status`: verifica si el proceso está activo y consulta `/api/health`.
- `start-windows.bat logs`: muestra y sigue el registro en `data/zeroxcryp.log`.
- `start-windows.bat restart`: detiene y vuelve a iniciar el servicio.
- `start-windows.bat stop`: detiene el servicio sin tocar la base de datos MySQL.

### Linux (Docker / Docker Compose)

En Linux se utiliza Docker Engine con Docker Compose para levantar la API de Python y MySQL 8.4:

```bash
bash ./start-linux.sh
```

El script crea `.env` con contraseñas aleatorias (fuera de Git), construye e inicia la API y MySQL, espera a que `/api/health` responda y abre el panel en `http://localhost:8000` (o el puerto configurado en `APP_PORT`). Para revisar registros usa `bash ./start-linux.sh logs`, para detener sin borrar el volumen `mysql_data` usa `stop` y para reconstruir/reiniciar usa `restart`.

Para publicar, asigna un dominio y configura TLS en un proxy; dirige el tráfico a `127.0.0.1:8000`. La APK requiere HTTPS. En desarrollo web puedes usar `http://localhost:8000`, que el navegador reconoce como contexto seguro local.

MySQL inicializa las tablas usando `database/schema.sql` en el primer arranque en Docker y conserva los datos en el volumen `mysql_data`. Para usar una base MySQL existente (en Windows o Linux), ejecuta `database/schema.sql` una vez y configura `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD` y `JWT_SECRET` en `.env`.

También se puede ejecutar manualmente sin lanzador:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r api\requirements-windows.txt
$env:MYSQL_HOST = "127.0.0.1"
$env:MYSQL_DATABASE = "zeroxcryp"
$env:MYSQL_USER = "zeroxcryp_app"
$env:MYSQL_PASSWORD = "tu-clave-mysql"
$env:JWT_SECRET = "pon-aqui-un-secreto-aleatorio-de-32-caracteres-o-mas"
uvicorn api.main:app --host 127.0.0.1 --port 8000
```

## Esquema MySQL

El script [database/schema.sql](database/schema.sql) crea:

- `users`: perfil, correo único, hash Argon2id, sal pública y verificador cifrado para derivar y comprobar la clave en el cliente.
- `vault_items`: notas y accesos con propietario, tipo, JSON cifrado, nonce, color y fechas.

La clave de cifrado no tiene columna y no llega a MySQL. No se almacena la contraseña de cuenta en claro.

## Usar la web y la APK

El panel web se sirve en la raíz de FastAPI. Inicia sesión con el correo, contraseña de cuenta y clave de cifrado. Las secciones **Notas** y **Accesos** permiten crear, editar, buscar y eliminar tarjetas. Los accesos muestran URL/lugar, usuario, fecha, botón para revelar la contraseña y botón de copia.

La APK Android usa un WebView para ofrecer exactamente el mismo panel. Al abrirla por primera vez solicita el origen HTTPS del servidor, por ejemplo `https://vault.tudominio.com`. Puedes cambiarlo desde el botón de ajustes del encabezado. La APK de GitHub Pages no se conecta a la página de descarga; necesita tu instancia de API Python activa.

Para compilar localmente, abre el proyecto Gradle Android o ejecuta `gradle --no-daemon assembleDebug`. El APK queda en `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions también compila y copia un APK al sitio de descarga.

## Tablas

`users` (uno a muchos) `vault_items`; la llave foránea elimina los registros cifrados de un usuario cuando se elimina su cuenta. Cada registro tiene UUID global e índice por dueño/fecha.
