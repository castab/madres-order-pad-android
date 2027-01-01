# A virtual router for trying the router package: OpenWrt 21.02 on an emulated 64-bit
# ARM machine, in a Docker container. See docs\ROUTER.md.
#
#   vm.ps1           makes it the first time, and starts it
#   vm.ps1 install   installs the package in server\dist\openwrt on it, as on a real router
param([ValidateSet('start', 'install')][string]$Action = 'start')
$ErrorActionPreference = 'Stop'

$name = 'orderpad-openwrt-vm'
$server = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

# Docker reports progress as errors, which mustn't stop the script; its exit code does.
function Invoke-Docker {
    $ErrorActionPreference = 'Continue'
    & docker @args
    if ($LASTEXITCODE -ne 0) { throw "docker $($args[0]) failed." }
}

if ($Action -eq 'install') {
    $package = Join-Path $server 'dist\openwrt\orderpad-station-gl-mt3000.tar.gz'
    if (-not (Test-Path $package)) {
        throw 'There is no package to install: run server\deploy\build.ps1 first.'
    }
    Invoke-Docker cp $package "${name}:/tmp/package.tar.gz"
    Invoke-Docker exec $name ssh router 'rm -rf /tmp/orderpad-station-gl-mt3000'
    Invoke-Docker exec $name scp -O /tmp/package.tar.gz router:/tmp/orderpad-station-gl-mt3000.tar.gz
    Invoke-Docker exec $name ssh router 'tar -xzf /tmp/orderpad-station-gl-mt3000.tar.gz -C /tmp && sh /tmp/orderpad-station-gl-mt3000/install.sh'
    return
}

if (-not (Invoke-Docker ps -aq --filter "name=^$name`$")) {
    $release = 'https://downloads.openwrt.org/releases/21.02.7/targets/armvirt/64'
    # SHA-256, from the release's sha256sums.
    $downloads = @{
        'openwrt-21.02.7-armvirt-64-Image'              = '09278dbb5e4a50336f003b715f1ff07fc742c3970f8b2bfed3902fa4393c6669'
        'openwrt-21.02.7-armvirt-64-rootfs-ext4.img.gz' = 'd03bfd335948e5be95af80a205f8736fb5bf6f34eb81039c50cf7277bd5f201a'
    }
    $cache = Join-Path $server 'dist\openwrt-vm'
    New-Item -ItemType Directory -Force $cache | Out-Null
    foreach ($file in $downloads.Keys) {
        $path = Join-Path $cache $file
        if (-not (Test-Path $path)) {
            Write-Host "Downloading $file"
            $ProgressPreference = 'SilentlyContinue' # the progress bar slows downloads badly
            Invoke-WebRequest -UseBasicParsing -Uri "$release/$file" -OutFile $path
        }
        if ((Get-FileHash -Algorithm SHA256 $path).Hash -ne $downloads[$file]) {
            Remove-Item $path
            throw "$file is not the expected file. It was removed; run this again."
        }
    }
    Invoke-Docker build --platform linux/amd64 -t $name --build-context "scripts=$PSScriptRoot" -f (Join-Path $PSScriptRoot 'Dockerfile') $cache
    # Only the station's port comes out, and only to this computer.
    Invoke-Docker create --name $name -p 127.0.0.1:28443:8443 $name | Out-Null
}

Invoke-Docker start $name | Out-Null
Write-Host 'Waiting for the router...'
$deadline = (Get-Date).AddMinutes(10)
do {
    Start-Sleep -Seconds 3
    if (-not (Invoke-Docker ps -q --filter "name=^$name`$")) { throw "It stopped. See: docker logs $name" }
    docker exec $name sh -c 'test -f /vm/ready && ssh router true >/dev/null 2>&1'
} while ($LASTEXITCODE -ne 0 -and (Get-Date) -lt $deadline)
if ($LASTEXITCODE -ne 0) { throw "The router did not answer. See: docker logs $name" }
Write-Host 'The virtual router is up. Its station, once installed, is at https://127.0.0.1:28443'
