[CmdletBinding()]
param([switch] $SetupOnly)
$ErrorActionPreference = 'Stop'
function New-LocalSecret {
    param([int] $Bytes = 48)
    $buffer = New-Object byte[] $Bytes
    $random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($buffer) } finally { $random.Dispose() }
    [Convert]::ToBase64String($buffer)
}
Push-Location -LiteralPath $PSScriptRoot
try {
    if (-not (Test-Path -LiteralPath '.env')) {
        $values = @(
            "DAFQORA_LOCAL_DB_ADMIN_PASSWORD=$(New-LocalSecret 36)"
            "DB_MIGRATION_PASSWORD=$(New-LocalSecret 36)"
            "DB_APP_PASSWORD=$(New-LocalSecret 36)"
            "JWT_SECRET=$(New-LocalSecret 48)"
        )
        Set-Content -LiteralPath '.env' -Value $values -Encoding Ascii
        Write-Host 'Created a private local .env. Do not share or commit it.'
    } else {
        Write-Host 'Using the existing .env without changing it.'
    }
    if ($SetupOnly) { return }
    docker compose config --quiet
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose config validation failed.' }
    Write-Host 'Dafqora local evaluation: http://127.0.0.1:8096/'
    docker compose up --build
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose failed. Inspect its error output above.' }
} finally {
    Pop-Location
}
