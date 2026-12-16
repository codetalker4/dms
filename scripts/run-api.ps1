$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'resolve-dotnet.ps1')
$dotnet = Resolve-DotnetSdk (Join-Path $PSScriptRoot '..')
& $dotnet run --project (Join-Path $PSScriptRoot '../backend/Distribution.Api') --launch-profile http
if ($LASTEXITCODE -ne 0) { throw 'API exited with an error.' }
