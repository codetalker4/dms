$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'resolve-dotnet.ps1')
$dotnet = Resolve-DotnetSdk (Join-Path $PSScriptRoot '..')
& $dotnet test (Join-Path $PSScriptRoot '../backend/Distribution.sln')
if ($LASTEXITCODE -ne 0) { throw 'Backend tests failed.' }
