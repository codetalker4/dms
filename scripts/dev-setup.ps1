$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'resolve-dotnet.ps1')
$dotnet = Resolve-DotnetSdk (Join-Path $PSScriptRoot '..')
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
    & $dotnet user-secrets set 'ConnectionStrings:Distribution' $connection --project $project | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not store database secret.' }
} finally { Remove-Item Env:DB_APP_PASSWORD -ErrorAction SilentlyContinue }
$keyBytes = New-Object byte[] 48
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $rng.GetBytes($keyBytes)
} finally {
    $rng.Dispose()
}
$key = [Convert]::ToBase64String($keyBytes)
& $dotnet user-secrets set 'Jwt:SigningKey' $key --project $project | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not store JWT secret.' }
$manager = Read-Host 'Manager username (leave blank to skip)'
if ($manager) {
    $managerSecure = Read-Host 'Manager password (8+ characters, uppercase, lowercase, digit, symbol)' -AsSecureString
    $managerPassword = [System.Net.NetworkCredential]::new('', $managerSecure).Password
    & $dotnet user-secrets set 'SEED_MANAGER_USERNAME' $manager --project $project | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not store manager username secret.' }
    & $dotnet user-secrets set 'SEED_MANAGER_PASSWORD' $managerPassword --project $project | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not store manager password secret.' }
}
$env:ASPNETCORE_ENVIRONMENT = 'Development'
& $dotnet run --project $project --no-launch-profile -- --migrate-and-exit
if ($LASTEXITCODE -ne 0) { throw 'Migration or seeding failed.' }
Write-Host 'Setup complete. Run scripts/run-api.ps1.'
