# Builds the router package into server\dist\openwrt: the station, and the tablet app it
# hands out, both from this checkout. Nothing is sent anywhere.
#
# The app needs your release key; see the README. -StationOnly leaves the app out.
param([switch]$StationOnly)
$ErrorActionPreference = 'Stop'
$server = Split-Path -Parent $PSScriptRoot
$android = Join-Path (Split-Path -Parent $server) 'android'
$out = Join-Path $server 'dist\openwrt'

$go = (Get-Command go -ErrorAction SilentlyContinue).Source
if (-not $go) { $go = Join-Path $env:ProgramFiles 'Go\bin\go.exe' }
$version = git -C $server describe --always --dirty
if (-not $version) { $version = 'dev' }

# The app first: if it can't be packaged, the last package is left as it was.
if (-not $StationOnly) {
    if (git -C $server status --porcelain) {
        Write-Warning 'There are uncommitted changes. The app is numbered by commit, so tablets that have this number already will not be offered them.'
    }
    & (Join-Path $android 'gradlew.bat') -p $android ':app:assembleRelease' --console=plain --quiet
    if ($LASTEXITCODE -ne 0) { throw 'The app build failed.' }
    $releases = Join-Path $android 'app\build\outputs\apk\release'
    $built = (Get-Content -Raw (Join-Path $releases 'output-metadata.json') | ConvertFrom-Json).elements[0]
    if ($built.outputFile -like '*unsigned*') {
        throw 'The app is unsigned: name your release key in your Gradle properties (see the README). To build the station alone, add -StationOnly.'
    }
    if ($built.versionCode -le 1) { throw 'The app has no version number. Build from a Git clone.' }
    $apk = Join-Path $releases $built.outputFile
}

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $out | Out-Null

# These are put back afterwards: they belong to the whole PowerShell session.
$saved = @{ GOOS = $env:GOOS; GOARCH = $env:GOARCH; CGO_ENABLED = $env:CGO_ENABLED }
Push-Location $server
try {
    $env:GOOS = 'linux'
    $env:GOARCH = 'arm64'
    $env:CGO_ENABLED = '0'
    & $go build -trimpath -ldflags "-s -w -X main.version=$version" -o (Join-Path $out 'orderpadd') ./cmd/orderpadd
    if ($LASTEXITCODE -ne 0) { throw 'The build failed.' }
}
finally {
    Pop-Location
    foreach ($name in $saved.Keys) { Set-Item -Path "env:$name" -Value $saved[$name] }
}

Copy-Item (Join-Path $PSScriptRoot 'openwrt\*') $out
if (-not $StationOnly) {
    Copy-Item $apk (Join-Path $out 'app.apk')
    # The station checks the hash, so a half-copied app is never handed to a tablet.
    $info = @{
        versionCode = $built.versionCode
        versionName = $built.versionName
        sha256      = (Get-FileHash -Algorithm SHA256 $apk).Hash.ToLower()
    } | ConvertTo-Json
    [IO.File]::WriteAllText((Join-Path $out 'app.json'), $info)
}
Get-ChildItem $out | Select-Object Name, Length | Format-Table -AutoSize
$app = if ($StationOnly) { 'without the app' } else { "with app $($built.versionName) (build $($built.versionCode))" }
Write-Host "Version $version built in $out, $app"
