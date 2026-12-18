#!/usr/bin/env bash
set -euo pipefail

release_id="${1:?Pass the Git commit SHA}"
[[ "$release_id" =~ ^[0-9a-f]{40}$ ]] || { echo 'Invalid release ID' >&2; exit 1; }
base=/opt/distribution
release="$base/releases/$release_id"
[[ -f "$release/Distribution.Api.dll" ]] || { echo 'Published API is missing' >&2; exit 1; }
[[ -f "$base/api.env" ]] || { echo 'Create /opt/distribution/api.env first' >&2; exit 1; }

set -a
# This file is owned by the deploy user, mode 600, and contains shell-quoted values.
source "$base/api.env"
set +a
export ASPNETCORE_ENVIRONMENT=Production

# Migrate and seed before switching the running release. Failure leaves it untouched.
dotnet "$release/Distribution.Api.dll" --migrate-and-exit

previous=''
if [[ -L "$base/current" ]]; then previous="$(readlink -f "$base/current")"; fi
ln -sfnT "$release" "$base/current.next"
mv -Tf "$base/current.next" "$base/current"

restore_previous() {
  if [[ -n "$previous" ]]; then
    ln -sfnT "$previous" "$base/current.next"
    mv -Tf "$base/current.next" "$base/current"
    sudo systemctl restart distribution-api.service || true
  else
    unlink "$base/current"
  fi
}

if ! sudo systemctl restart distribution-api.service; then
  restore_previous
  echo 'Service restart failed; restored previous release' >&2
  exit 1
fi

for attempt in {1..20}; do
  if curl --fail --silent --show-error --max-time 4 http://127.0.0.1:5080/health/ready >/dev/null 2>&1; then
    echo "Deployed $release_id"
    exit 0
  fi
  sleep 1
done

restore_previous
echo 'Health check failed; restored previous release' >&2
exit 1
