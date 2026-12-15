$ErrorActionPreference = 'Stop'
if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) { throw 'dotnet not found. Install the .NET 10 SDK. See README.' }
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) { throw 'psql not found. Install PostgreSQL and add its bin directory to PATH. See README.' }
$secure = Read-Host 'New database app password' -AsSecureString
$env:DB_APP_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
if (-not $env:DB_APP_PASSWORD) { throw 'Database password is required.' }
$project = Join-Path $PSScriptRoot '../backend/Distribution.Api'
try {
    & (Join-Path $PSScriptRoot 'db/setup.ps1')
    $dbHost = if ($env:DB_HOST) { $env:DB_HOST } else { 'localhost' }
    $dbPort = if ($env:DB_PORT) { $env:DB_PORT } else { '5432' }
    $dbName = if ($env:DB_NAME) { $env:DB_NAME } else { 'distribution_dev' }
    $dbUser = if ($env:DB_APP_USER) { $env:DB_APP_USER } else { 'distribution_app' }
    $connection = "Host=$dbHost;Port=$dbPort;Database=$dbName;Username=$dbUser;Password=$env:DB_APP_PASSWORD"
    & dotnet user-secrets set 'ConnectionStrings:Distribution' $connection --project $project | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not store database secret.' }
} finally { Remove-Item Env:DB_APP_PASSWORD -ErrorAction SilentlyContinue }
$key = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
& dotnet user-secrets set 'Jwt:SigningKey' $key --project $project | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not store JWT secret.' }
$manager = Read-Host 'Manager username (leave blank to skip)'
if ($manager) {
    $managerSecure = Read-Host 'Manager password (at least 8 characters)' -AsSecureString
    $managerPassword = [System.Net.NetworkCredential]::new('', $managerSecure).Password
    & dotnet user-secrets set 'SEED_MANAGER_USERNAME' $manager --project $project | Out-Null
    & dotnet user-secrets set 'SEED_MANAGER_PASSWORD' $managerPassword --project $project | Out-Null
}
$env:ASPNETCORE_ENVIRONMENT = 'Development'
& dotnet run --project $project --no-launch-profile -- --migrate-and-exit
if ($LASTEXITCODE -ne 0) { throw 'Migration or seeding failed.' }
Write-Host 'Setup complete. Run scripts/run-api.ps1.'
