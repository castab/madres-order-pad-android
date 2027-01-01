# Builds the Windows installer into server\dist\windows. Needs Go and Inno Setup 6.4 or
# newer (winget install JRSoftware.InnoSetup). Nothing is installed or sent anywhere.
param([ValidatePattern('^\d+\.\d+\.\d+([-+][0-9A-Za-z.-]+)?$')][string]$Version = '0.0.0-dev')
$ErrorActionPreference = 'Stop'
$server = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$out = Join-Path $server 'dist\windows'

$go = (Get-Command go -ErrorAction SilentlyContinue).Source
if (-not $go) { $go = Join-Path $env:ProgramFiles 'Go\bin\go.exe' }
$compiler = (Get-Command iscc -ErrorAction SilentlyContinue).Source
if (-not $compiler) {
    $compiler = @((Join-Path $env:LOCALAPPDATA 'Programs'), ${env:ProgramFiles(x86)}, $env:ProgramFiles) |
        ForEach-Object { Join-Path $_ 'Inno Setup 6\ISCC.exe' } | Where-Object { Test-Path $_ } | Select-Object -First 1
}
if (-not $compiler) { throw 'Inno Setup 6 is not installed: winget install JRSoftware.InnoSetup' }

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $out | Out-Null
$binary = Join-Path $out 'orderpad-station.exe'

# These are put back afterwards: they belong to the whole PowerShell session.
$saved = @{ GOOS = $env:GOOS; GOARCH = $env:GOARCH; CGO_ENABLED = $env:CGO_ENABLED }
Push-Location $server
try {
    $env:GOOS = 'windows'
    $env:GOARCH = 'amd64'
    $env:CGO_ENABLED = '0'
    & $go build -trimpath -ldflags "-s -w -X main.version=$Version" -o $binary ./cmd/orderpad-station
    if ($LASTEXITCODE -ne 0) { throw 'The build failed.' }
}
finally {
    Pop-Location
    foreach ($name in $saved.Keys) { Set-Item -Path "env:$name" -Value $saved[$name] }
}

$numeric = $Version -replace '[-+].*$', ''
$license = Join-Path (Split-Path -Parent $server) 'LICENSE'
& $compiler /Qp "/DVersion=$Version" "/DNumericVersion=$numeric" "/DBinary=$binary" "/DLicense=$license" "/O$out" (Join-Path $PSScriptRoot 'setup.iss')
if ($LASTEXITCODE -ne 0) { throw 'The installer could not be built.' }
Get-ChildItem $out | Select-Object Name, Length | Format-Table -AutoSize
