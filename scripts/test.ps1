$ErrorActionPreference = 'Stop'
if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) { throw 'dotnet not found. Install the .NET 10 SDK.' }
& dotnet test (Join-Path $PSScriptRoot '../backend/Distribution.sln')
if ($LASTEXITCODE -ne 0) { throw 'Backend tests failed.' }
