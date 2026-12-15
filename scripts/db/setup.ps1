$ErrorActionPreference = 'Stop'
function Value($name, $fallback) { $v = [Environment]::GetEnvironmentVariable($name); if ($v) { return $v }; return $fallback }
$dbHost = Value 'DB_HOST' 'localhost'; $dbPort = Value 'DB_PORT' '5432'
$dbName = Value 'DB_NAME' 'distribution_dev'; $dbUser = Value 'DB_APP_USER' 'distribution_app'
$superuser = Value 'PG_SUPERUSER' 'postgres'
if (-not $env:DB_APP_PASSWORD) { throw 'Set DB_APP_PASSWORD before running scripts/db/setup.ps1' }
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) { throw 'psql not found. Install PostgreSQL and add its bin directory to PATH. See README.' }
& psql -X -v ON_ERROR_STOP=1 -h $dbHost -p $dbPort -U $superuser -d postgres -v "app_user=$dbUser" -v "app_password=$env:DB_APP_PASSWORD" -v "db_name=$dbName" -f (Join-Path $PSScriptRoot 'init.sql')
if ($LASTEXITCODE -ne 0) { throw 'Database setup failed.' }
Write-Host "Database ready: Host=$dbHost;Port=$dbPort;Database=$dbName;Username=$dbUser"
Write-Host 'Set ConnectionStrings:Distribution with this connection string and Password in dotnet user-secrets.'
