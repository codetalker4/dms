$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../resolve-dotnet.ps1')
$dbName = if ($env:DB_NAME) { $env:DB_NAME } else { 'distribution_dev' }
if (-not $dbName.EndsWith('_dev')) { throw 'Refusing reset: DB_NAME must end in _dev' }
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) { throw 'psql not found. Install PostgreSQL and add its bin directory to PATH.' }
$dotnet = Resolve-DotnetSdk (Join-Path $PSScriptRoot '../..')
if (-not $env:DB_APP_PASSWORD) {
    $secure = Read-Host 'Database app password' -AsSecureString
    $env:DB_APP_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
}
if (-not $env:DB_APP_PASSWORD) { throw 'Database app password is required.' }
$answer = Read-Host "Drop all data in $dbName? Type the database name to confirm"
if ($answer -cne $dbName) { throw 'Cancelled.' }
$dbHost = if ($env:DB_HOST) { $env:DB_HOST } else { 'localhost' }
$dbPort = if ($env:DB_PORT) { $env:DB_PORT } else { '5432' }
$superuser = if ($env:PG_SUPERUSER) { $env:PG_SUPERUSER } else { 'postgres' }
& psql -X -v ON_ERROR_STOP=1 -h $dbHost -p $dbPort -U $superuser -d postgres -v "db_name=$dbName" -f (Join-Path $PSScriptRoot 'drop.sql')
if ($LASTEXITCODE -ne 0) { throw 'Database reset failed.' }
& (Join-Path $PSScriptRoot 'setup.ps1')
$dbUser = if ($env:DB_APP_USER) { $env:DB_APP_USER } else { 'distribution_app' }
$project = Join-Path $PSScriptRoot '../../backend/Distribution.Api'
& $dotnet user-secrets set 'ConnectionStrings:Distribution' "Host=$dbHost;Port=$dbPort;Database=$dbName;Username=$dbUser;Password=$env:DB_APP_PASSWORD" --project $project | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not store database secret.' }
Remove-Item Env:DB_APP_PASSWORD -ErrorAction SilentlyContinue
$env:ASPNETCORE_ENVIRONMENT = 'Development'
& $dotnet run --project $project --no-launch-profile -- --migrate-and-exit
if ($LASTEXITCODE -ne 0) { throw 'Migration or seeding failed.' }
