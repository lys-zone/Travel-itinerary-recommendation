# Export the business database as the container init script.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\export_db.ps1
# The checkin training table is excluded (TD-23).

param(
    [string]$Mysqldump = '',
    [string]$OutFile = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $OutFile) {
    $OutFile = Join-Path $root 'deploy\initdb\01_travel_rec.sql'
}

# Load .env
$config = @{}
$envFile = Join-Path $root '.env'
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z0-9_]+)\s*=(.*)$') {
            $config[$matches[1]] = $matches[2].Trim()
        }
    }
}

$dbHost = if ($config['MYSQL_HOST']) { $config['MYSQL_HOST'] } else { '127.0.0.1' }
$dbPort = if ($config['MYSQL_PORT']) { $config['MYSQL_PORT'] } else { '3306' }
$dbUser = if ($config['MYSQL_USER']) { $config['MYSQL_USER'] } else { 'root' }
$dbPassword = $config['MYSQL_PASSWORD']
$dbName = if ($config['MYSQL_DB']) { $config['MYSQL_DB'] } else { 'travel_rec' }

# Locate mysqldump: argument > PATH > common install locations
if (-not $Mysqldump) {
    $cmd = Get-Command mysqldump -ErrorAction SilentlyContinue
    if ($cmd) { $Mysqldump = $cmd.Source }
}
if (-not $Mysqldump -or -not (Test-Path $Mysqldump)) {
    $candidates = @(
        'D:\MySQL\MySQL Server 8.0\bin\mysqldump.exe',
        'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqldump.exe',
        'D:\tools\mysql\bin\mysqldump.exe'
    )
    foreach ($candidate in $candidates) {
        if (Test-Path $candidate) { $Mysqldump = $candidate; break }
    }
}
if (-not $Mysqldump) {
    throw 'mysqldump not found. Pass -Mysqldump "C:\path\to\mysqldump.exe"'
}

$dumpArgs = @(
    "--host=$dbHost",
    "--port=$dbPort",
    "--user=$dbUser",
    "--password=$dbPassword",
    '--single-transaction',
    '--set-gtid-purged=OFF',
    '--default-character-set=utf8mb4',
    '--skip-lock-tables',
    '--no-tablespaces',
    "--ignore-table=$dbName.checkin",
    "--result-file=$OutFile",
    $dbName
)

New-Item -ItemType Directory -Force -Path (Split-Path -Parent $OutFile) | Out-Null
Write-Host "[export] $Mysqldump -> $OutFile"
& $Mysqldump @dumpArgs
if ($LASTEXITCODE -ne 0) {
    throw "mysqldump exited with code $LASTEXITCODE"
}

$size = [math]::Round((Get-Item $OutFile).Length / 1MB, 1)
Write-Host "[export] done, $size MB (checkin excluded)" -ForegroundColor Green
