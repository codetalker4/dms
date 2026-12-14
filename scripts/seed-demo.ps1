param(
    [string]$ApiBase = 'http://localhost:8080',
    [string]$ManagerUsername = $env:SEED_MANAGER_USERNAME,
    [string]$ManagerPassword = $env:SEED_MANAGER_PASSWORD,
    [string]$ExecutivePassword
)

$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($ManagerUsername) -or [string]::IsNullOrWhiteSpace($ManagerPassword) -or [string]::IsNullOrWhiteSpace($ExecutivePassword)) {
    throw 'Supply manager credentials through environment variables and -ExecutivePassword with at least 8 characters.'
}
$session = Invoke-RestMethod -Method Post -Uri "$ApiBase/api/v1/auth/login" -ContentType 'application/json' -Body (@{userName=$ManagerUsername; password=$ManagerPassword} | ConvertTo-Json)
$headers = @{Authorization="Bearer $($session.accessToken)"}

function Add-Demo($route, $body) {
    try {
        Invoke-RestMethod -Method Post -Uri "$ApiBase/api/v1/$route" -Headers $headers -ContentType 'application/json' -Body ($body | ConvertTo-Json -Depth 8) | Out-Null
    } catch {
        if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 409) { return }
        throw
    }
}

Add-Demo 'users' @{fullName='Demo Delivery Executive'; userName='demo-executive'; phoneNumber='+919000000001'; password=$ExecutivePassword; role='DeliveryExecutive'}

for ($i=1; $i -le 10; $i++) {
    Add-Demo 'products' @{sku=('DEMO-{0:D2}' -f $i); name=('Demo Food Product {0}' -f $i); description='Fictional demo item'; unitOfMeasure='box'; quantity=100; price=(50 + $i)}
}
for ($i=1; $i -le 15; $i++) {
    Add-Demo 'stores?confirmDuplicate=true' @{name=('Demo Store {0:D2}' -f $i); sizeCategory=@('Small','Medium','Large')[($i-1)%3]; address=('Fictional address {0}, Bengaluru' -f $i); phoneNumber=('+91910000{0:D4}' -f $i); latitude=(12.9000 + $i * 0.001); longitude=(77.5000 + $i * 0.001); gpsAccuracyMeters=8.0}
}
Write-Host 'Demo seed requests completed. Stores may be duplicated if this script is run again; use a fresh local database.'
