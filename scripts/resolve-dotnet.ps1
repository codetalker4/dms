function Resolve-DotnetSdk {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot)

    $commands = @(Get-Command dotnet -CommandType Application -All -ErrorAction SilentlyContinue)
    $candidates = @($commands | ForEach-Object { $_.Source })
    $candidates += Join-Path $RepositoryRoot '.tools/dotnet/dotnet.exe'

    foreach ($candidate in $candidates) {
        if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) { continue }
        try {
            $sdks = @(& $candidate --list-sdks 2>$null)
            if ($LASTEXITCODE -eq 0 -and @($sdks | Where-Object { $_ -match '^10\.' }).Count -gt 0) {
                return $candidate
            }
        } catch {
            # Try the next installation if this one cannot list SDKs.
        }
    }

    throw 'No .NET 10 SDK found. Install the .NET 10 SDK or place it in .tools\dotnet. A .NET runtime alone is insufficient. See README.'
}
