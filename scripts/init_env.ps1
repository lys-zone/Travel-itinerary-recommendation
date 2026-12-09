# Generate .env with random secrets for Docker deployment.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\init_env.ps1
#        powershell -ExecutionPolicy Bypass -File scripts\init_env.ps1 -Force

param([switch]$Force)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$template = Join-Path $root '.env.example'
$target = Join-Path $root '.env'

if (-not (Test-Path $template)) { throw '.env.example is missing.' }
if ((Test-Path $target) -and -not $Force) {
    throw '.env already exists. Use -Force to overwrite it.'
}

function New-Secret([int]$length) {
    $chars = 'abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789'
    $bytes = New-Object byte[] $length
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $builder = New-Object System.Text.StringBuilder
    foreach ($b in $bytes) { [void]$builder.Append($chars[$b % $chars.Length]) }
    return $builder.ToString()
}

$mysqlPwd = New-Secret 24
$redisPwd = New-Secret 24
$rabbitPwd = New-Secret 24
$jwtSecret = New-Secret 48

$content = Get-Content $template -Raw -Encoding UTF8
$content = $content -replace '(?m)^MYSQL_ROOT_PASSWORD=.*$', "MYSQL_ROOT_PASSWORD=$mysqlPwd"
$content = $content -replace '(?m)^REDIS_PASSWORD=.*$', "REDIS_PASSWORD=$redisPwd"
$content = $content -replace '(?m)^RABBITMQ_PASSWORD=.*$', "RABBITMQ_PASSWORD=$rabbitPwd"
$content = $content -replace '(?m)^JWT_SECRET=.*$', "JWT_SECRET=$jwtSecret"

# UTF-8 without BOM: a BOM would make Docker Compose read the first key as "\uFEFFWEB_PORT".
[System.IO.File]::WriteAllText($target, $content, (New-Object System.Text.UTF8Encoding($false)))

Write-Host '.env created:' -ForegroundColor Green
Write-Host "  MYSQL_ROOT_PASSWORD=$mysqlPwd"
Write-Host "  REDIS_PASSWORD=$redisPwd"
Write-Host "  RABBITMQ_PASSWORD=$rabbitPwd"
Write-Host "  JWT_SECRET=$jwtSecret"
Write-Host 'Next: docker compose up -d --build'
