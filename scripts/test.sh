#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v dotnet >/dev/null || { echo 'dotnet not found. Install the .NET 10 SDK.' >&2; exit 1; }
dotnet test "$root/backend/Distribution.sln"
