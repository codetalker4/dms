#!/usr/bin/env bash
set -euo pipefail
db_host="${DB_HOST:-localhost}"; db_port="${DB_PORT:-5432}"
db_name="${DB_NAME:-distribution_dev}"; superuser="${PG_SUPERUSER:-postgres}"
[[ "$db_name" == *_dev ]] || { echo 'Refusing reset: DB_NAME must end in _dev' >&2; exit 1; }
read -r -p "Drop all data in $db_name? Type the database name to confirm: " answer
[[ "$answer" == "$db_name" ]] || { echo 'Cancelled.'; exit 1; }
psql -X -v ON_ERROR_STOP=1 -h "$db_host" -p "$db_port" -U "$superuser" -d postgres \
  -v "db_name=$db_name" -f "$(dirname "$0")/drop.sql"
"$(dirname "$0")/setup.sh"
root="$(cd "$(dirname "$0")/../.." && pwd)"
ASPNETCORE_ENVIRONMENT=Development dotnet run --project "$root/backend/Distribution.Api" --no-launch-profile -- --migrate-and-exit
