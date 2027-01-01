# Builds the package for a GL-MT3000 router, server\dist\openwrt\orderpad-station-gl-mt3000.tar.gz.
# Nothing is sent anywhere. Runs on Windows, and with PowerShell on Linux. See docs\ROUTER.md.
param([string]$Version)
$ErrorActionPreference = 'Stop'
$server = Split-Path -Parent $PSScriptRoot
$out = Join-Path $server 'dist/openwrt'
$name = 'orderpad-station-gl-mt3000'
$package = Join-Path $out $name

$go = (Get-Command go -ErrorAction SilentlyContinue).Source
if (-not $go) { $go = Join-Path $env:ProgramFiles 'Go\bin\go.exe' }
if (-not $Version) { $Version = git -C $server describe --always --dirty }
if (-not $Version) { $Version = 'dev' }

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $package | Out-Null

# These are put back afterwards: they belong to the whole PowerShell session.
$saved = @{ GOOS = $env:GOOS; GOARCH = $env:GOARCH; CGO_ENABLED = $env:CGO_ENABLED }
Push-Location $server
try {
    $env:GOOS = 'linux'
    $env:GOARCH = 'arm64'
    $env:CGO_ENABLED = '0'
    & $go build -trimpath -ldflags "-s -w -X main.version=$Version" -o (Join-Path $package 'orderpad-station') ./cmd/orderpad-station
    if ($LASTEXITCODE -ne 0) { throw 'The build failed.' }
}
finally {
    Pop-Location
    foreach ($key in $saved.Keys) { Set-Item -Path "env:$key" -Value $saved[$key] }
}

Copy-Item (Join-Path $PSScriptRoot 'openwrt/*') $package
Copy-Item (Join-Path (Split-Path -Parent $server) 'LICENSE') $package
# The installer sets every mode and owner itself.
Push-Location $out
try {
    # By its name alone: some versions of tar take "C:" for a computer.
    tar -czf "$name.tar.gz" $name
    if ($LASTEXITCODE -ne 0) { throw 'The package could not be made.' }
}
finally { Pop-Location }
Get-ChildItem $package, "$package.tar.gz" | Select-Object Name, Length | Format-Table -AutoSize
Write-Host "Version $Version built: $package.tar.gz"
