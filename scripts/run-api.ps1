$ErrorActionPreference = 'Stop'
if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) { throw 'dotnet not found. Install the .NET 10 SDK. See README.' }
& dotnet run --project (Join-Path $PSScriptRoot '../backend/Distribution.Api') --launch-profile http
if ($LASTEXITCODE -ne 0) { throw 'API exited with an error.' }
