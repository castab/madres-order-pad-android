# Tries the installer for real, with the simulated printer: installs, updates and removes the
# station, AND DELETES ITS DATA. Only for a computer that is thrown away afterwards, such as
# GitHub's. As administrator, with the environment variable CI set to true. First and Second
# are installers that build.ps1 made, still with their own names: First of version 0.0.1.
param([Parameter(Mandatory)][string]$First, [Parameter(Mandatory)][string]$Second)
$ErrorActionPreference = 'Stop'
if ($env:CI -ne 'true') { throw 'This installs a station and deletes its data. Set CI to true on a computer that may lose it.' }

$First = (Resolve-Path $First).Path
$Second = (Resolve-Path $Second).Path
if ((Split-Path -Leaf $Second) -notmatch '^OrderPadStation-Setup-(.+)\.exe$') { throw 'Second has lost its name.' }
$version = $Matches[1]
$folder = Join-Path $env:ProgramFiles 'Order Pad Station'
$program = Join-Path $folder 'orderpad-station.exe'
$root = Join-Path $env:ProgramData 'Order Pad Station'
$logs = Join-Path ([IO.Path]::GetTempPath()) "orderpad-test-$PID"
foreach ($path in $folder, $root) { if (Test-Path $path) { throw "A station is already installed here ($path)." } }
New-Item -ItemType Directory $logs | Out-Null

function Step($text) { Write-Host "`n== $text" }
function Assert($truth, $text) {
    if (-not $truth) { throw "FAILED: $text" }
    Write-Host "ok: $text"
}
function Invoke-Setup($path, [string[]]$more) {
    $arguments = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$logs\setup.log`"") + @($more | Where-Object { $_ })
    (Start-Process $path -ArgumentList $arguments -Wait -PassThru).ExitCode
}
# Returns the exit code and what was said. Errors on the program's side mustn't stop this script.
function Invoke-Station {
    $ErrorActionPreference = 'Continue'
    $said = (& $program @args 2>&1 | ForEach-Object { "$_" }) -join "`n"
    [pscustomobject]@{ Code = $LASTEXITCODE; Said = $said }
}
function Get-Check { if ((Invoke-Station access status).Said -match 'Station check: (\S+)') { $Matches[1] } }
function Get-StationService { Get-CimInstance Win32_Service -Filter "Name='OrderPadStation'" }
function Get-Rules { Get-NetFirewallRule -DisplayName 'Order Pad Station' -ErrorAction SilentlyContinue }
function Wait-For($text, [scriptblock]$Condition) {
    $deadline = (Get-Date).AddSeconds(60)
    while (-not (& $Condition)) {
        if ((Get-Date) -gt $deadline) { throw "FAILED: $text" }
        Start-Sleep -Milliseconds 500
    }
    Write-Host "ok: $text"
}
function Uninstall-Station {
    $code = (Start-Process (Join-Path $folder 'unins000.exe') -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART' -Wait -PassThru).ExitCode
    Assert ($code -eq 0) 'the uninstaller succeeds'
    Wait-For 'the program, service and firewall rules are gone' {
        -not (Test-Path $folder) -and -not (Get-StationService) -and @(Get-Rules).Count -eq 0
    }
}

try {
    Step 'It refuses, and changes nothing'
    Assert ((Invoke-Setup $First) -ne 0) 'a first install needs a printer'
    Assert ((Invoke-Setup $First '/PRINTER=a/b') -ne 0) 'the printer has to be an address'
    Assert (-not (Test-Path $folder) -and -not (Test-Path $root)) 'nothing was installed'

    Step 'It installs without questions'
    Assert ((Invoke-Setup $First '/PRINTER=sim', '/NAME="Test kitchen"') -eq 0) 'the installer succeeds'
    $service = Get-StationService
    Assert ($service.State -eq 'Running' -and $service.StartMode -eq 'Auto') 'the service runs, and starts with Windows'
    Assert ($service.StartName -eq 'NT SERVICE\OrderPadStation') 'it has its own account'
    $patience = (Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\OrderPadStation').PreshutdownTimeout
    Assert ($patience -eq 150000) 'a print may finish before Windows shuts down'
    Assert (@(Get-Rules).Count -eq 2) 'the firewall lets devices in'
    Assert (@(Get-Rules | Get-NetFirewallAddressFilter | Where-Object RemoteAddress -ne 'LocalSubnet').Count -eq 0) 'and nobody from other networks'
    Assert ((Invoke-Station version).Said -eq '0.0.1') 'it is the first version'
    Assert ((Invoke-Station settings).Said -match 'Test kitchen') 'it has its name'
    Assert ((curl.exe -sk https://127.0.0.1:8443/v1/health) -match '"ok":true') 'it answers'
    $check = Get-Check
    Assert $check 'it has a station check'

    Step 'Other people are kept out'
    $password = ConvertTo-SecureString ("Aa1!" + [guid]::NewGuid().ToString('N')) -AsPlainText -Force
    New-LocalUser orderpad-test -Password $password | Out-Null
    try {
        $person = New-Object PSCredential "$env:COMPUTERNAME\orderpad-test", $password
        $as = @{ Credential = $person; WorkingDirectory = 'C:\'; Wait = $true; PassThru = $true; WindowStyle = 'Hidden' }
        # To tell being refused from not being able to start anything at all.
        $can = Start-Process cmd.exe -ArgumentList "/c type `"$folder\LICENSE.txt`" >nul" @as
        Assert ($can.ExitCode -eq 0) 'another user can run programs here'
        $key = Start-Process cmd.exe -ArgumentList "/c type `"$root\data\key.pem`" >nul" @as
        Assert ($key.ExitCode -ne 0) "another user can't read the station's key"
        $status = Start-Process $program -ArgumentList 'access', 'status' @as
        Assert ($status.ExitCode -ne 0) "another user can't use its commands"
    }
    finally { Remove-LocalUser orderpad-test }

    Step 'Codes, a backup and settings'
    Assert ((Invoke-Station access mint).Code -eq 0) 'it makes a sign-in code'
    Assert ((Invoke-Station backup "$logs\copy").Code -eq 0) 'it makes a backup'
    foreach ($file in 'station.db', 'cert.pem', 'key.pem') { Assert ((Get-Item "$logs\copy\$file").Length -gt 0) "the backup has $file" }
    Assert ((Invoke-Station settings printer printer.example).Said -match 'running with it') 'it restarts with another printer'
    Assert ((Invoke-Station settings).Said -match 'printer\.example:9100') 'and uses it'
    Assert ((Invoke-Station settings printer 'x y').Code -ne 0) 'a bad address is refused'

    Step 'It comes back after a crash'
    $before = (Get-StationService).ProcessId
    Stop-Process -Id $before -Force
    Wait-For 'it runs again' { $now = Get-StationService; $now.State -eq 'Running' -and $now.ProcessId -ne $before -and (Get-Check) -eq $check }

    Step 'An update keeps the station and its settings'
    Assert ((Invoke-Setup $Second) -eq 0) 'the installer succeeds'
    Assert ((Invoke-Station version).Said -eq $version) 'it is the second version'
    Assert ((Get-Check) -eq $check) 'it is the same station'
    Assert ((Invoke-Station settings).Said -match 'printer\.example:9100') 'it has the same printer'

    Step 'Removing it keeps the orders'
    Uninstall-Station
    Assert (Test-Path "$root\data\station.db") 'the orders are still there'
    Assert ((Invoke-Setup $Second) -eq 0) 'it installs again without naming a printer'
    Assert ((Get-Check) -eq $check) 'as the same station'

    Step 'A backup moves it to another computer'
    Assert ((Invoke-Station service remove -purge).Code -eq 0) 'the station is deleted'
    Assert ((Invoke-Setup $Second '/PRINTER=sim') -eq 0) 'a new one is installed'
    Assert ((Get-Check) -ne $check) 'it is another station'
    # As docs/STATION.md says to.
    Stop-Service OrderPadStation
    Copy-Item "$logs\copy\*" "$env:ProgramData\Order Pad Station\data" -Force
    Start-Service OrderPadStation
    Wait-For 'it is the station that was backed up' { (Get-Check) -eq $check }

    Step 'The orders can be deleted too'
    Assert ((Invoke-Station service remove -purge).Code -eq 0) 'the station removes itself with its data'
    Assert (-not (Test-Path $root)) 'the data is gone'
    Uninstall-Station
    Write-Host "`nAll passed."
}
catch {
    Write-Host "$_" -ForegroundColor Red
    foreach ($file in "$logs\setup.log", "$root\logs\station.log") {
        if (Test-Path $file) { Write-Host "`n$file"; Get-Content $file -Tail 40 }
    }
    exit 1
}
finally { Remove-Item -Recurse -Force $logs -ErrorAction SilentlyContinue }
