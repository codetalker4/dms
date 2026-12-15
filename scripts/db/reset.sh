#!/usr/bin/env bash
set -euo pipefail
db_host="${DB_HOST:-localhost}"; db_port="${DB_PORT:-5432}"
db_name="${DB_NAME:-distribution_dev}"; superuser="${PG_SUPERUSER:-postgres}"
[[ "$db_name" == *_dev ]] || { echo 'Refusing reset: DB_NAME must end in _dev' >&2; exit 1; }
command -v psql >/dev/null || { echo 'psql not found. Install PostgreSQL and add its bin directory to PATH.' >&2; exit 1; }
command -v dotnet >/dev/null || { echo 'dotnet not found. Install the .NET 10 SDK.' >&2; exit 1; }
if [[ -z "${DB_APP_PASSWORD:-}" ]]; then
  read -r -s -p 'Database app password: ' DB_APP_PASSWORD; echo
  [[ -n "$DB_APP_PASSWORD" ]] || { echo 'Database app password is required.' >&2; exit 1; }
  export DB_APP_PASSWORD
fi
read -r -p "Drop all data in $db_name? Type the database name to confirm: " answer
[[ "$answer" == "$db_name" ]] || { echo 'Cancelled.'; exit 1; }
drop_args=(-X -v ON_ERROR_STOP=1 -d postgres -v "db_name=$db_name" -f "$(dirname "$0")/drop.sql")
if ! psql -h "$db_host" -p "$db_port" -U "$superuser" "${drop_args[@]}"; then
  if [[ "$(uname -s)" == Linux && "$db_host" == localhost && "$superuser" == postgres ]] && command -v sudo >/dev/null; then
    sudo -u postgres psql "${drop_args[@]}"
  else
    exit 1
  fi
fi
"$(dirname "$0")/setup.sh"
root="$(cd "$(dirname "$0")/../.." && pwd)"
db_user="${DB_APP_USER:-distribution_app}"
dotnet user-secrets set "ConnectionStrings:Distribution" "Host=$db_host;Port=$db_port;Database=$db_name;Username=$db_user;Password=$DB_APP_PASSWORD" --project "$root/backend/Distribution.Api" >/dev/null
unset DB_APP_PASSWORD
ASPNETCORE_ENVIRONMENT=Development dotnet run --project "$root/backend/Distribution.Api" --no-launch-profile -- --migrate-and-exit
