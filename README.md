# ZeroXCryp · notas y accesos

ZeroXCryp ahora usa una arquitectura compartida: panel web y APK Android se conectan a una API de Python que guarda registros cifrados en MySQL. La clave de cifrado se deriva dentro del navegador/dispositivo y no se envía a la API.

## Datos y cifrado

- El correo y la contraseña de cuenta sirven para autenticación. La API guarda la contraseña de cuenta como hash Argon2id.
- La clave de cifrado es una frase distinta. El cliente deriva una clave AES-256-GCM con PBKDF2-HMAC-SHA256 y una sal aleatoria de cuenta. Un verificador cifrado permite detectar una clave incorrecta incluso cuando la bóveda aún está vacía. Cada nota/acceso recibe un nonce AES-GCM nuevo.
- MySQL guarda tipo, color, nonce y texto cifrado. Títulos, notas, URLs, nombres de usuario y contraseñas quedan dentro del contenido cifrado.
- La clave de cifrado solo vive en memoria mientras el usuario está conectado. Al cerrar sesión o recargar el panel hay que volver a introducirla.
- Si se pierde la clave de cifrado, no hay recuperación del contenido. No existe recuperación de cuenta por correo en esta versión.
- Al mostrar un favicon de dominio, el navegador carga el icono sugerido de Google Favicon Service, por lo que Google recibe el dominio de esa tarjeta. Las tarjetas conservan color e inicial si no hay URL.

## Ejecutar el servidor

Se necesita Docker con Docker Compose y un servidor que pueda servir HTTPS. En desarrollo puedes abrir `http://localhost:8000` en la misma computadora; los navegadores consideran `localhost` un contexto seguro para WebCrypto. Para usar la APK o acceder desde otra computadora, configura HTTPS con un proxy como Caddy o Nginx.

Instala Docker Desktop en Windows o Docker Engine/Compose en Linux. Al primer arranque el script crea `.env` con contraseñas aleatorias y lo deja fuera de Git.

Windows PowerShell:

```powershell
.\start-windows.ps1
```

Linux:

```bash
bash ./start-linux.sh
```

Ambos comandos construyen e inician la API y MySQL, esperan a que `/api/health` responda y abren el panel en `http://localhost:8000`. Para revisar registros usa `./start-windows.ps1 logs` o `bash ./start-linux.sh logs`. Para detener servicios sin borrar la base usa el modo `stop`; los datos permanecen en el volumen `mysql_data`. `restart` vuelve a construir la API.

Para publicar, asigna un dominio y configura TLS en un proxy; dirige el tráfico a `127.0.0.1:8000`. La APK requiere HTTPS. En desarrollo web puedes usar `http://localhost:8000`, que el navegador reconoce como contexto seguro local.

MySQL inicializa las tablas usando `database/schema.sql` en el primer arranque y conserva los datos en el volumen Docker `mysql_data`. Para usar una base ya existente, ejecuta el script SQL manualmente y configura `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_DATABASE`, `MYSQL_USER` y `MYSQL_PASSWORD` en el proceso de Python.

También se puede ejecutar sin Docker:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r api\requirements.txt
$env:MYSQL_HOST = "127.0.0.1"
$env:MYSQL_DATABASE = "zeroxcryp"
$env:MYSQL_USER = "zeroxcryp_app"
$env:MYSQL_PASSWORD = "tu-clave-mysql"
$env:JWT_SECRET = "pon-aqui-un-secreto-aleatorio-de-32-caracteres-o-mas"
uvicorn api.main:app --host 0.0.0.0 --port 8000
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
