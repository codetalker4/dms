#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v dotnet >/dev/null || { echo 'dotnet not found. Install the .NET 10 SDK. See README.' >&2; exit 1; }
command -v psql >/dev/null || { echo 'psql not found. Install PostgreSQL and add its bin directory to PATH. See README.' >&2; exit 1; }
command -v openssl >/dev/null || { echo 'openssl not found. Install OpenSSL to generate a JWT key.' >&2; exit 1; }
read -r -s -p 'New database app password: ' DB_APP_PASSWORD; echo
[[ -n "$DB_APP_PASSWORD" ]] || { echo 'Database password is required.' >&2; exit 1; }
export DB_APP_PASSWORD
"$root/scripts/db/setup.sh"
db_host="${DB_HOST:-localhost}"; db_port="${DB_PORT:-5432}"
db_name="${DB_NAME:-distribution_dev}"; db_user="${DB_APP_USER:-distribution_app}"
connection="Host=$db_host;Port=$db_port;Database=$db_name;Username=$db_user;Password=$DB_APP_PASSWORD"
dotnet user-secrets set "ConnectionStrings:Distribution" "$connection" --project "$root/backend/Distribution.Api" >/dev/null
unset DB_APP_PASSWORD connection
jwt_key="$(openssl rand -base64 48)"
dotnet user-secrets set "Jwt:SigningKey" "$jwt_key" --project "$root/backend/Distribution.Api" >/dev/null
unset jwt_key
read -r -p 'Manager username (leave blank to skip): ' manager
if [[ -n "$manager" ]]; then
  read -r -s -p 'Manager password (8+ characters, uppercase, lowercase, digit, symbol): ' manager_password; echo
  dotnet user-secrets set "SEED_MANAGER_USERNAME" "$manager" --project "$root/backend/Distribution.Api" >/dev/null
  dotnet user-secrets set "SEED_MANAGER_PASSWORD" "$manager_password" --project "$root/backend/Distribution.Api" >/dev/null
  unset manager_password
fi
ASPNETCORE_ENVIRONMENT=Development dotnet run --project "$root/backend/Distribution.Api" --no-launch-profile -- --migrate-and-exit
echo 'Setup complete. Run scripts/run-api.sh.'
