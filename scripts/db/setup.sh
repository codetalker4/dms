#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
db_host="${DB_HOST:-localhost}"; db_port="${DB_PORT:-5432}"
db_name="${DB_NAME:-distribution_dev}"; db_user="${DB_APP_USER:-distribution_app}"
superuser="${PG_SUPERUSER:-postgres}"
: "${DB_APP_PASSWORD:?Set DB_APP_PASSWORD before running scripts/db/setup.sh}"
command -v psql >/dev/null || { echo 'psql not found. Install PostgreSQL and add its bin directory to PATH. See README.' >&2; exit 1; }
sql_args=(-X -v ON_ERROR_STOP=1 -d postgres -v "app_user=$db_user" -v "app_password=$DB_APP_PASSWORD" -v "db_name=$db_name" -f "$root/scripts/db/init.sql")
if ! psql -h "$db_host" -p "$db_port" -U "$superuser" "${sql_args[@]}"; then
  if [[ "$(uname -s)" == Linux && "$db_host" == localhost && "$superuser" == postgres ]] && command -v sudo >/dev/null; then
    echo 'TCP superuser connection failed; trying local peer authentication.' >&2
    sudo -u postgres psql "${sql_args[@]}"
  else
    exit 1
  fi
fi
echo "Database ready: Host=$db_host;Port=$db_port;Database=$db_name;Username=$db_user"
echo 'Set ConnectionStrings:Distribution with this connection string and Password in dotnet user-secrets.'
