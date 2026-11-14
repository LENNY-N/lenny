param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$BaseUrl
)

$ErrorActionPreference = "Stop"
$base = $BaseUrl.TrimEnd('/')
$suffix = [Guid]::NewGuid().ToString("N")
$email = "staging-smoke-$suffix@example.test"
$password = "Staging-smoke-$suffix"

function Invoke-Json {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        [object]$Body,
        [string]$AccessToken
    )

    $headers = @{}
    if ($AccessToken) { $headers.Authorization = "Bearer $AccessToken" }
    $arguments = @{
        Method = $Method
        Uri = "$base$Path"
        Headers = $headers
        ContentType = "application/json"
    }
    if ($null -ne $Body) { $arguments.Body = ($Body | ConvertTo-Json -Depth 10 -Compress) }
    Invoke-RestMethod @arguments
}

Write-Host "Checking health..."
$health = Invoke-RestMethod -Method Get -Uri "$base/actuator/health"
if ($health.status -ne "UP") { throw "Actuator health was not UP" }

Write-Host "Registering disposable customer..."
$registration = Invoke-Json -Method Post -Path "/api/v1/auth/register/customers" -Body @{
    email = $email
    password = $password
}
if (-not $registration.accessToken -or -not $registration.refreshToken) {
    throw "Registration did not return both tokens"
}

Write-Host "Checking authenticated account..."
$me = Invoke-Json -Method Get -Path "/api/v1/me" -AccessToken $registration.accessToken
if ($me.email -ne $email -or $me.roles -notcontains "CUSTOMER") {
    throw "The /me response did not match the disposable customer"
}

Write-Host "Checking native login..."
$login = Invoke-Json -Method Post -Path "/api/v1/auth/login" -Body @{ email = $email; password = $password }
if (-not $login.accessToken) { throw "Login did not return an access token" }

Write-Host "Rotating refresh token..."
$rotated = Invoke-Json -Method Post -Path "/api/v1/auth/refresh" -Body @{ refreshToken = $registration.refreshToken }
if (-not $rotated.refreshToken -or $rotated.refreshToken -eq $registration.refreshToken) {
    throw "Refresh token rotation did not occur"
}

Write-Host "Logging out the rotated session..."
Invoke-Json -Method Post -Path "/api/v1/auth/logout" -AccessToken $rotated.accessToken | Out-Null

Write-Host "Confirming the revoked refresh token is rejected..."
try {
    Invoke-Json -Method Post -Path "/api/v1/auth/refresh" -Body @{ refreshToken = $rotated.refreshToken } | Out-Null
    throw "A revoked refresh token was unexpectedly accepted"
} catch {
    $statusCode = [int]$_.Exception.Response.StatusCode
    if ($statusCode -ne 401) { throw }
}

Write-Host "Staging smoke test passed. Disposable account: $email"
