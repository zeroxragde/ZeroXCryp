param(
    [ValidateSet("start", "stop", "logs", "restart")]
    [string]$Mode = "start"
)

$ErrorActionPreference = "Stop"
Set-Location -LiteralPath $PSScriptRoot

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw "No encontré Docker. Instala e inicia Docker Desktop y vuelve a ejecutar este script."
}

if ($Mode -eq "stop") {
    docker compose down
    exit $LASTEXITCODE
}
if ($Mode -eq "logs") {
    docker compose logs -f app mysql
    exit $LASTEXITCODE
}
if (-not (Test-Path -LiteralPath ".env")) {
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        function New-RandomSecret([int]$Length, $Generator) {
            $bytes = New-Object byte[] $Length
            $Generator.GetBytes($bytes)
            return [Convert]::ToBase64String($bytes).TrimEnd("=").Replace("+", "-").Replace("/", "_")
        }
        try {
            $rootSecret = New-RandomSecret 40 $rng
            $appSecret = New-RandomSecret 40 $rng
            $jwtSecret = New-RandomSecret 48 $rng
        } finally {
            $rng.Dispose()
        }
        $envText = "MYSQL_ROOT_PASSWORD=$rootSecret`nMYSQL_PASSWORD=$appSecret`nJWT_SECRET=$jwtSecret`nAPP_PORT=8000`n"
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::WriteAllText((Join-Path $PSScriptRoot ".env"), $envText, $utf8NoBom)
        Write-Host "Creé .env con secretos aleatorios. Guárdalo: contiene las claves de tu base de datos." -ForegroundColor Yellow
}
$envText = Get-Content -LiteralPath ".env" -Raw
if ($envText -match "replace-with") {
    throw "El archivo .env todavía contiene valores de ejemplo. Cambia esos secretos y vuelve a iniciar."
}
docker compose up --build -d
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$healthUrl = "http://localhost:8000/api/health"
$ready = $false
for ($attempt = 0; $attempt -lt 60; $attempt++) {
    try {
        $response = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 2
        if ($response.ok) { $ready = $true; break }
    } catch { Start-Sleep -Seconds 2 }
}
if (-not $ready) {
    Write-Host "El servicio aún no respondió. Revisa los registros con: .\start-windows.ps1 logs" -ForegroundColor Yellow
    exit 1
}
Write-Host "ZeroXCryp está disponible en http://localhost:8000" -ForegroundColor Green
Start-Process "http://localhost:8000"
