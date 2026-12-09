# Generate deploy/initdb/01_schema.sql.gz and 02_seed.sql.gz from the local MySQL.
# Usage:
#   powershell -ExecutionPolicy Bypass -File scripts\gen_initdb.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\gen_initdb.ps1 -Port 3306 -Password 123456
#
# Notes:
#   - schema: all table structures, no rows.
#   - seed: poi / poi_photo / poi_tag / poi_hours / district_bbox only.
#   - checkin (training set), users, itineraries, interaction and rec_log are excluded.
#   - Password defaults to MYSQL_ROOT_PASSWORD in .env.

param(
    [string]$HostName = '127.0.0.1',
    [int]$Port = 3306,
    [string]$User = 'root',
    [string]$Password = '',
    [string]$Database = 'travel_rec',
    [string]$Mysqldump = '',
    [string]$OutDir = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $OutDir) { $OutDir = Join-Path $root 'deploy\initdb' }

# Read .env for the root password
$envFile = Join-Path $root '.env'
$config = @{}
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match '^\s*([A-Za-z0-9_]+)\s*=(.*)$') {
            $config[$matches[1]] = $matches[2].Trim()
        }
    }
}
if (-not $Password) {
    if ($config['MYSQL_ROOT_PASSWORD']) { $Password = $config['MYSQL_ROOT_PASSWORD'] }
    elseif ($config['MYSQL_PASSWORD']) { $Password = $config['MYSQL_PASSWORD'] }
}
if (-not $Password) {
    throw 'MySQL password is missing. Pass -Password or set MYSQL_ROOT_PASSWORD in .env.'
}

# Locate mysqldump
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
    throw 'mysqldump not found. Pass -Mysqldump "C:\path\to\mysqldump.exe".'
}

function Invoke-Dump {
    param(
        [string]$OutFile,
        [string[]]$Options = @(),
        [string[]]$Tables = @()
    )
    $dumpArgs = @(
        "--host=$HostName",
        "--port=$Port",
        "--user=$User",
        "--password=$Password",
        '--single-transaction',
        '--skip-lock-tables',
        '--set-gtid-purged=OFF',
        '--no-tablespaces',
        '--skip-comments',
        '--default-character-set=utf8mb4',
        "--result-file=$OutFile"
    ) + $Options + @($Database) + $Tables

    & $Mysqldump @dumpArgs
    if ($LASTEXITCODE -ne 0) { throw "mysqldump failed with exit code $LASTEXITCODE" }
}

function Compress-Gzip {
    param([string]$Source, [string]$Target)
    $in = [System.IO.File]::OpenRead($Source)
    try {
        $out = [System.IO.File]::Create($Target)
        try {
            $gz = New-Object System.IO.Compression.GZipStream($out, [System.IO.Compression.CompressionMode]::Compress)
            try { $in.CopyTo($gz) } finally { $gz.Dispose() }
        } finally { $out.Dispose() }
    } finally { $in.Dispose() }
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$tempDir = Join-Path $env:TEMP ('travel_initdb_' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $tempDir | Out-Null

try {
    $schemaSql = Join-Path $tempDir '01_schema.sql'
    $seedSql = Join-Path $tempDir '02_seed.sql'

    Write-Host '[1/4] dumping schema (no data)...'
    Invoke-Dump -OutFile $schemaSql -Options @('--no-data')

    Write-Host '[2/4] dumping seed data...'
    Invoke-Dump -OutFile $seedSql -Options @('--no-create-info') `
        -Tables @('poi', 'poi_photo', 'poi_tag', 'poi_hours', 'district_bbox', 'product', 'product_sku')

    $schemaGz = Join-Path $OutDir '01_schema.sql.gz'
    $seedGz = Join-Path $OutDir '02_seed.sql.gz'

    Write-Host '[3/4] compressing...'
    Compress-Gzip -Source $schemaSql -Target $schemaGz
    Compress-Gzip -Source $seedSql -Target $seedGz

    Write-Host '[4/4] done:'
    foreach ($file in @($schemaGz, $seedGz)) {
        $size = [math]::Round((Get-Item $file).Length / 1MB, 2)
        Write-Host ("  {0}  {1} MB" -f (Split-Path -Leaf $file), $size)
    }
} finally {
    Remove-Item -Recurse -Force $tempDir -ErrorAction SilentlyContinue
}
