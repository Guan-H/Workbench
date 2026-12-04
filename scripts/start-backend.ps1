[CmdletBinding()]
param([string]$LanAddress = '')

$ErrorActionPreference = 'Stop'
if ($LanAddress) {
    $parsedAddress = $null
    if (-not [Net.IPAddress]::TryParse($LanAddress, [ref]$parsedAddress) -or
            $parsedAddress.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork) {
        throw 'LanAddress must be the IPv4 address of this computer.'
    }
    $origins = if ($env:PRIVATE_SPACE_ALLOWED_ORIGINS) { $env:PRIVATE_SPACE_ALLOWED_ORIGINS.Split(',') } else { @('http://127.0.0.1:5173', 'http://localhost:5173') }
    $env:PRIVATE_SPACE_ALLOWED_ORIGINS = (@($origins) + "http://${LanAddress}:5173" | Select-Object -Unique) -join ','
}
$projectRoot = Split-Path -Parent $PSScriptRoot
$envPath = Join-Path $projectRoot 'deploy/.env'
if (-not (Test-Path -LiteralPath $envPath)) {
    throw 'Run scripts/start-local.ps1 first to prepare local MySQL and credentials.'
}
$settings = @{}
foreach ($line in Get-Content -LiteralPath $envPath) {
    if ($line -match '^([A-Z_]+)=(.*)$') {
        $settings[$Matches[1]] = $Matches[2]
    }
}
foreach ($name in @('MYSQL_DATABASE', 'MYSQL_USER', 'MYSQL_PASSWORD', 'MYSQL_PORT')) {
    if ([string]::IsNullOrWhiteSpace($settings[$name])) { throw "Missing $name in deploy/.env" }
}
if ($settings.MYSQL_PASSWORD -eq 'change-this-local-password') {
    throw 'Replace example passwords in deploy/.env, or use start-local.ps1 to generate a new local configuration.'
}
$env:DB_URL = "jdbc:mysql://127.0.0.1:$($settings.MYSQL_PORT)/$($settings.MYSQL_DATABASE)?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC"
$env:DB_USERNAME = $settings.MYSQL_USER
$env:DB_PASSWORD = $settings.MYSQL_PASSWORD
$env:PRIVATE_SPACE_STORAGE_PATH = Join-Path $projectRoot 'data/objects'
$setupPath = Join-Path $projectRoot 'deploy/setup-token.local'
if (-not (Test-Path -LiteralPath $setupPath)) {
    $setupCredential = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    [IO.File]::WriteAllText($setupPath, $setupCredential, [Text.UTF8Encoding]::new($false))
}
$env:PRIVATE_SPACE_SETUP_TOKEN = [IO.File]::ReadAllText($setupPath).Trim()
$aiKeyPath = Join-Path $projectRoot 'deploy/ai-encryption-key.local'
if (-not $env:PRIVATE_SPACE_AI_ENCRYPTION_KEY -and (Test-Path -LiteralPath $aiKeyPath)) {
    $env:PRIVATE_SPACE_AI_ENCRYPTION_KEY = [IO.File]::ReadAllText($aiKeyPath).Trim()
}
$mailKeyPath = Join-Path $projectRoot 'deploy/mail-encryption-key.local'
if (-not $env:PRIVATE_SPACE_MAIL_ENCRYPTION_KEY) {
    if (-not (Test-Path -LiteralPath $mailKeyPath)) {
        $mailKey = [Text.Encoding]::ASCII.GetBytes(
            [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
        $keyFile = [IO.File]::Open($mailKeyPath, [IO.FileMode]::CreateNew)
        try {
            $keyFile.Write($mailKey, 0, $mailKey.Length)
        } finally {
            $keyFile.Dispose()
        }
    }
    $env:PRIVATE_SPACE_MAIL_ENCRYPTION_KEY = [IO.File]::ReadAllText($mailKeyPath).Trim()
}
if ($IsWindows -and -not $env:PRIVATE_SPACE_READING_PROXY_URL) {
    # Only reading-source traffic follows the existing Windows proxy; local Office/API traffic is unchanged.
    $readingTarget = [Uri]'https://www.nasa.gov/feed/'
    $readingProxy = [Net.WebRequest]::GetSystemWebProxy().GetProxy($readingTarget)
    if ($readingProxy -and $readingProxy.AbsoluteUri -ne $readingTarget.AbsoluteUri -and
            $readingProxy.Scheme -eq 'http' -and -not $readingProxy.UserInfo) {
        $env:PRIVATE_SPACE_READING_PROXY_URL = $readingProxy.GetLeftPart([UriPartial]::Authority)
    }
}
$officePath = Join-Path $projectRoot 'deploy/office.local'
if (Test-Path -LiteralPath $officePath) {
    foreach ($officeLine in Get-Content -LiteralPath $officePath) {
        if ($officeLine -match '^ONLYOFFICE_JWT_SECRET=(.+)$') { $env:PRIVATE_SPACE_OFFICE_JWT_SECRET = $Matches[1] }
    }
    $env:PRIVATE_SPACE_OFFICE_ENABLED = 'true'
}
Write-Host 'If this is the first run, open deploy/setup-token.local and enter that one-time credential in the initialization page.'
$mavenRepository = Join-Path $projectRoot '.m2-cache/repository'

Push-Location "$projectRoot/backend"
try {
    & mvn "-Dmaven.repo.local=$mavenRepository" spring-boot:run
    if ($LASTEXITCODE -ne 0) { throw 'Backend exited unsuccessfully.' }
} finally {
    Pop-Location
}
