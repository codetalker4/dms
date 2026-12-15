$ErrorActionPreference = 'Stop'
$dbName = if ($env:DB_NAME) { $env:DB_NAME } else { 'distribution_dev' }
if (-not $dbName.EndsWith('_dev')) { throw 'Refusing reset: DB_NAME must end in _dev' }
$answer = Read-Host "Drop all data in $dbName? Type the database name to confirm"
if ($answer -cne $dbName) { throw 'Cancelled.' }
$dbHost = if ($env:DB_HOST) { $env:DB_HOST } else { 'localhost' }
$dbPort = if ($env:DB_PORT) { $env:DB_PORT } else { '5432' }
$superuser = if ($env:PG_SUPERUSER) { $env:PG_SUPERUSER } else { 'postgres' }
& psql -X -v ON_ERROR_STOP=1 -h $dbHost -p $dbPort -U $superuser -d postgres -v "db_name=$dbName" -f (Join-Path $PSScriptRoot 'drop.sql')
if ($LASTEXITCODE -ne 0) { throw 'Database reset failed.' }
& (Join-Path $PSScriptRoot 'setup.ps1')
$env:ASPNETCORE_ENVIRONMENT = 'Development'
& dotnet run --project (Join-Path $PSScriptRoot '../../backend/Distribution.Api') --no-launch-profile -- --migrate-and-exit
if ($LASTEXITCODE -ne 0) { throw 'Migration or seeding failed.' }
