# Builds the package for a GL-MT3000 router into server\dist\openwrt. Nothing is sent
# anywhere. The station usually runs in a container instead; see docs\ROUTER.md.
$ErrorActionPreference = 'Stop'
$server = Split-Path -Parent $PSScriptRoot
$out = Join-Path $server 'dist\openwrt'

$go = (Get-Command go -ErrorAction SilentlyContinue).Source
if (-not $go) { $go = Join-Path $env:ProgramFiles 'Go\bin\go.exe' }
$version = git -C $server describe --always --dirty
if (-not $version) { $version = 'dev' }

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $out | Out-Null

# These are put back afterwards: they belong to the whole PowerShell session.
$saved = @{ GOOS = $env:GOOS; GOARCH = $env:GOARCH; CGO_ENABLED = $env:CGO_ENABLED }
Push-Location $server
try {
    $env:GOOS = 'linux'
    $env:GOARCH = 'arm64'
    $env:CGO_ENABLED = '0'
    & $go build -trimpath -ldflags "-s -w -X main.version=$version" -o (Join-Path $out 'orderpad-station') ./cmd/orderpad-station
    if ($LASTEXITCODE -ne 0) { throw 'The build failed.' }
}
finally {
    Pop-Location
    foreach ($name in $saved.Keys) { Set-Item -Path "env:$name" -Value $saved[$name] }
}

Copy-Item (Join-Path $PSScriptRoot 'openwrt\*') $out
Get-ChildItem $out | Select-Object Name, Length | Format-Table -AutoSize
Write-Host "Version $version built in $out"
