[CmdletBinding()]
param(
    [ValidateNotNullOrEmpty()]
    [string]$Branch = "main",
    [switch]$SkipUpdate,
    [switch]$NoCache
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$repoRoot = Split-Path -Parent $PSScriptRoot
$composeFile = Join-Path $repoRoot "docker-compose.local.yml"
$envFile = Join-Path $repoRoot ".env.docker.local"

function Invoke-Checked {
    param(
        [Parameter(Mandatory = $true)][string]$Command,
        [Parameter(Mandatory = $true)][string[]]$Arguments
    )

    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Command failed with exit code $LASTEXITCODE"
    }
}

function New-LocalEnvironmentFile {
    $jwtBytes = New-Object byte[] 48
    $databaseBytes = New-Object byte[] 24
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $random.GetBytes($jwtBytes)
        $random.GetBytes($databaseBytes)
    } finally {
        $random.Dispose()
    }

    $jwtSecret = [Convert]::ToBase64String($jwtBytes)
    $databasePassword = ([BitConverter]::ToString($databaseBytes)).Replace("-", "").ToLowerInvariant()
    $lines = @(
        "POSTGRES_DB=skilled_services",
        "POSTGRES_USER=skilled_services",
        "POSTGRES_PASSWORD=$databasePassword",
        "JWT_SECRET_BASE64=$jwtSecret",
        "BACKEND_PORT=8082",
        "CORS_ALLOWED_ORIGINS=http://localhost:3000,http://localhost:5173,http://localhost:8081",
        "GOOGLE_ALLOWED_CLIENT_IDS="
    )
    $utf8WithoutBom = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllLines($envFile, $lines, $utf8WithoutBom)
    Write-Host "Created private local configuration at .env.docker.local"
}

Push-Location $repoRoot
try {
    & docker info *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker is not running" }
    & docker compose version *> $null
    if ($LASTEXITCODE -ne 0) { throw "Docker Compose v2 is required" }

    if (-not $SkipUpdate) {
        $changes = & git status --porcelain --untracked-files=normal
        if ($LASTEXITCODE -ne 0) { throw "Unable to inspect the Git working tree" }
        if ($changes) {
            throw "The working tree has local changes. Commit/stash them, or rerun with -SkipUpdate."
        }

        Invoke-Checked "git" @("fetch", "origin", $Branch)
        $currentBranch = (& git branch --show-current).Trim()
        if ($LASTEXITCODE -ne 0) { throw "Unable to determine the current Git branch" }
        if ($currentBranch -ne $Branch) {
            & git show-ref --verify --quiet "refs/heads/$Branch"
            if ($LASTEXITCODE -eq 0) {
                Invoke-Checked "git" @("switch", $Branch)
            } else {
                Invoke-Checked "git" @("switch", "--create", $Branch, "--track", "origin/$Branch")
            }
        }
        Invoke-Checked "git" @("pull", "--ff-only", "origin", $Branch)
    }

    if (-not (Test-Path -LiteralPath $envFile)) {
        New-LocalEnvironmentFile
    }
    if (-not (Select-String -LiteralPath $envFile -Pattern '^MESSAGE_ENCRYPTION_KEY_BASE64=' -Quiet)) {
        $messageKeyBytes = New-Object byte[] 32
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $random.GetBytes($messageKeyBytes) } finally { $random.Dispose() }
        $messageKey = [Convert]::ToBase64String($messageKeyBytes)
        [IO.File]::AppendAllText($envFile, "`nMESSAGE_ENCRYPTION_KEY_BASE64=$messageKey`n")
    }

    $compose = @("compose", "--file", $composeFile, "--env-file", $envFile)
    Invoke-Checked "docker" ($compose + @("config", "--quiet"))

    if ($NoCache) {
        Invoke-Checked "docker" ($compose + @("build", "--no-cache", "backend"))
        Invoke-Checked "docker" ($compose + @("up", "--detach", "--remove-orphans", "--wait", "--wait-timeout", "180"))
    } else {
        Invoke-Checked "docker" ($compose + @("up", "--detach", "--build", "--remove-orphans", "--wait", "--wait-timeout", "180"))
    }

    Invoke-Checked "docker" ($compose + @("ps"))
    $portLine = Get-Content -LiteralPath $envFile | Where-Object { $_ -like "BACKEND_PORT=*" } | Select-Object -First 1
    $backendPort = if ($portLine) { $portLine.Split("=", 2)[1] } else { "8082" }
    Write-Host "Backend is ready: http://localhost:$backendPort"
    Write-Host "Swagger UI: http://localhost:$backendPort/swagger-ui.html"
} finally {
    Pop-Location
}
