param(
    [string]$ApiBase = 'http://localhost:5080',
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
        Invoke-RestMethod -Method Post -Uri "$ApiBase/api/v1/$route" -Headers $headers -ContentType 'application/json' -Body ($body | ConvertTo-Json -Depth 8)
    } catch {
        if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 409) { return }
        throw
    }
}

$demoExecutive = Add-Demo 'users' @{fullName='Demo Delivery Executive'; userName='demo-executive'; phoneNumber='+919000000001'; password=$ExecutivePassword; role='DeliveryExecutive'}

$demoProducts = @()
for ($i=1; $i -le 10; $i++) {
    $demoProducts += Add-Demo 'products' @{sku=('DEMO-{0:D2}' -f $i); name=('Demo Food Product {0}' -f $i); description='Fictional demo item'; unitOfMeasure='box'; quantity=100; price=(50 + $i)}
}
$demoStores = @()
for ($i=1; $i -le 15; $i++) {
    $demoStores += Add-Demo 'stores?confirmDuplicate=true' @{name=('Demo Store {0:D2}' -f $i); sizeCategory=@('Small','Medium','Large')[($i-1)%3]; address=('Fictional address {0}, Bengaluru' -f $i); phoneNumber=('+91910000{0:D4}' -f $i); latitude=(12.9000 + $i * 0.001); longitude=(77.5000 + $i * 0.001); gpsAccuracyMeters=8.0}
}

Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Net.Http
$photoClient = [Net.Http.HttpClient]::new()
$photoClient.DefaultRequestHeaders.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $session.accessToken)
function Add-DemoPhoto([string]$route, [Drawing.Color]$color) {
    $bitmap = [Drawing.Bitmap]::new(192, 192)
    $graphics = [Drawing.Graphics]::FromImage($bitmap)
    $stream = [IO.MemoryStream]::new()
    $form = [Net.Http.MultipartFormDataContent]::new()
    try {
        $graphics.Clear($color)
        $graphics.FillRectangle([Drawing.Brushes]::White, 36, 36, 120, 120)
        $graphics.FillEllipse([Drawing.Brushes]::Gray, 64, 64, 64, 64)
        $bitmap.Save($stream, [Drawing.Imaging.ImageFormat]::Png)
        $part = [Net.Http.ByteArrayContent]::new($stream.ToArray())
        $part.Headers.ContentType = [Net.Http.Headers.MediaTypeHeaderValue]::new('image/png')
        $form.Add($part, 'file', 'demo.png')
        $response = $photoClient.PutAsync("$ApiBase/api/v1/$route", $form).GetAwaiter().GetResult()
        try { $response.EnsureSuccessStatusCode() | Out-Null } finally { $response.Dispose() }
    } finally {
        $form.Dispose()
        $stream.Dispose()
        $graphics.Dispose()
        $bitmap.Dispose()
    }
}
try {
    $product = $demoProducts | Where-Object id | Select-Object -First 1
    $store = $demoStores | Where-Object id | Select-Object -First 1
    if ($product) { Add-DemoPhoto "products/$($product.id)/image" ([Drawing.Color]::SteelBlue) }
    if ($store) { Add-DemoPhoto "stores/$($store.id)/image" ([Drawing.Color]::SeaGreen) }
    if ($demoExecutive) { Add-DemoPhoto "users/$($demoExecutive.id)/image" ([Drawing.Color]::SlateBlue) }
    if ($product -and $store) {
        foreach ($destination in @($demoStores | Where-Object id | Select-Object -First 3)) {
            Add-Demo "stores/$($destination.id)/deliveries" @{idempotencyKey=[guid]::NewGuid().ToString(); notes='Demo delivery'; items=@(@{productId=$product.id; quantity=2})} | Out-Null
        }
    }
} finally {
    $photoClient.Dispose()
}
Write-Host 'Demo seed requests completed. Stores may be duplicated if this script is run again; use a fresh local database.'
