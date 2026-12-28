# Checks that release builds are signed with the key they are given, and refused without one.
# It builds temporary copies of this folder with throwaway keys. It never reads
# keystore.properties or a real key, and touches no device. The three groups run at
# once, each in its own copy; -Group runs one of them.
param([ValidateSet('all', 'file', 'environment', 'refusals')][string]$Group = 'all')

$ErrorActionPreference = 'Stop'
if ($Group -eq 'all') {
    $runs = foreach ($name in 'file', 'environment', 'refusals') {
        $log = [IO.Path]::GetTempFileName()
        $arguments = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -Group $name"
        $process = Start-Process powershell.exe $arguments -NoNewWindow -PassThru -RedirectStandardOutput $log
        $null = $process.Handle # Without this, PowerShell loses the exit code.
        [pscustomobject]@{ Process = $process; Log = $log }
    }
    $failed = $false
    foreach ($run in $runs) {
        $run.Process.WaitForExit()
        Get-Content $run.Log
        Remove-Item $run.Log
        if ($run.Process.ExitCode) { $failed = $true }
    }
    exit [int]$failed
}
$android = Split-Path $PSScriptRoot
$names = 'ORDERPAD_KEYSTORE', 'ORDERPAD_KEYSTORE_PASSWORD', 'ORDERPAD_KEY_ALIAS', 'ORDERPAD_KEY_PASSWORD'
$work = Join-Path ([IO.Path]::GetTempPath()) "opsign-$([guid]::NewGuid().ToString('N').Substring(0, 8))"
$copy = Join-Path $work 'android'
$settings = Join-Path $copy 'keystore.properties'
$outputs = Join-Path $copy 'app\build\outputs'
$apk = Join-Path $outputs 'apk\release\app-release.apk'
$aab = Join-Path $outputs 'bundle\release\app-release.aab'
$package = ':app:assembleRelease', ':app:bundleRelease'
$secrets = @()
$script:failures = 0
$script:builds = 0

function Write-Result([string]$name, [string[]]$problems) {
    if ($problems) {
        $script:failures++
        Write-Host "FAIL  $name" -ForegroundColor Red
        $problems | ForEach-Object { Write-Host "      $_" }
    } else { Write-Host "ok    $name" }
}

function Set-Signing($values) {
    foreach ($name in $names) {
        $value = $null
        if ($values) { $value = $values[$name] }
        [Environment]::SetEnvironmentVariable($name, $value)
    }
}

function Write-Settings($values) {
    $lines = foreach ($name in $names) {
        if ($values.ContainsKey($name)) { "$name=" + ($values[$name] -replace '\\', '\\' -replace '^ ', '\ ') }
    }
    [IO.File]::WriteAllLines($settings, [string[]]$lines)
}

function Remove-Settings { if (Test-Path $settings) { Remove-Item $settings } }

# A copy of a key's settings with some changed; a null removes one.
function Edit-Key($key, $changes) {
    $edited = $key.Clone()
    foreach ($name in $changes.Keys) {
        if ($null -eq $changes[$name]) { $edited.Remove($name) } else { $edited[$name] = $changes[$name] }
    }
    $edited
}

function New-Key([string]$file, [string]$alias, [string]$password, [string]$owner) {
    $path = (Join-Path $work $file) -replace '\\', '/'
    $env:CHECK_PASSWORD = $password
    # keytool reports progress on stderr, which PowerShell would take for an error.
    cmd /c "`"$env:JAVA_HOME\bin\keytool.exe`" -genkeypair -keystore `"$path`" -storetype PKCS12 -alias $alias -keyalg RSA -keysize 2048 -validity 30 -dname `"$owner`" -storepass:env CHECK_PASSWORD 2>nul" | Out-Null
    if ($LASTEXITCODE) { throw "keytool couldn't make $file" }
    @{ ORDERPAD_KEYSTORE = $path; ORDERPAD_KEYSTORE_PASSWORD = $password; ORDERPAD_KEY_ALIAS = $alias; ORDERPAD_KEY_PASSWORD = $password }
}

function Get-Fingerprint([string[]]$text) {
    $found = $text | Select-String 'SHA-?256(?: digest)?: *([0-9A-Fa-f:]{64,95})' | Select-Object -First 1
    if ($found) { ($found.Matches[0].Groups[1].Value -replace ':').ToLower() } else { 'none' }
}

function Get-KeyFingerprint($key) {
    $env:CHECK_PASSWORD = $key.ORDERPAD_KEYSTORE_PASSWORD
    Get-Fingerprint (& "$env:JAVA_HOME\bin\keytool.exe" -list -v -keystore $key.ORDERPAD_KEYSTORE -storepass:env CHECK_PASSWORD)
}

function Get-ApkSigner([string]$file) { cmd /c "`"$apksigner`" verify --print-certs `"$file`" 2>nul" }

function Get-ApkFingerprint([string]$file) {
    $out = Get-ApkSigner $file
    if ($LASTEXITCODE) { 'unverified' } else { Get-Fingerprint $out }
}

# Lint has nothing to do with signing, and is slow. The small heap lets three builds run at
# once. A background Gradle keeps the output pipe and the folder it was started with, so it
# gets a window of its own, and starts outside the copy.
function Invoke-Gradle([string[]]$tasks) {
    $script:builds++
    $log = Join-Path $work "build-$($script:builds).log"
    $command = "`"$copy\gradlew.bat`" -p `"$copy`" $($tasks -join ' ') --continue --console=plain --no-watch-fs -Dorg.gradle.jvmargs=-Xmx1536m -x :app:lintVitalRelease"
    $process = Start-Process cmd.exe "/c `"$command > `"$log`" 2>&1`"" -WorkingDirectory ([IO.Path]::GetTempPath()) -WindowStyle Hidden -PassThru
    $null = $process.Handle
    $process.WaitForExit()
    $code = $process.ExitCode
    $text = [IO.File]::ReadAllText($log)
    $leaks = @($secrets | Where-Object { $text.Contains($_) })
    [pscustomobject]@{ Failed = $code -ne 0; Text = $text; Leaked = $leaks.Count -gt 0; Log = $log }
}

function Test-Signed([string]$name, [string]$fingerprint, [switch]$Reused) {
    $build = Invoke-Gradle $package
    $problems = @()
    if ($build.Leaked) { $problems += 'the output shows a password' }
    if ($build.Failed) { $problems += 'the build failed:', $build.Text } else {
        if ((Get-ApkFingerprint $apk) -ne $fingerprint) { $problems += 'the APK has another signer' }
        if (-not ((& "$env:JAVA_HOME\bin\jarsigner.exe" -verify $aab) -match '^jar verified')) { $problems += 'the AAB is not signed' }
        if ((Get-Fingerprint (& "$env:JAVA_HOME\bin\keytool.exe" -printcert -jarfile $aab)) -ne $fingerprint) { $problems += 'the AAB has another signer' }
        if ($Reused -and $build.Text -notmatch 'Configuration cache entry reused') { $problems += 'the configuration cache was not reused' }
    }
    Write-Result $name $problems
}

function Test-Refused([string]$name, [string[]]$expected, [string[]]$tasks = $package, [switch]$MayBeStale) {
    $build = Invoke-Gradle $tasks
    $problems = @()
    if ($build.Leaked) { $problems += 'the output shows a password' }
    if (-not $build.Failed) { $problems += 'the build succeeded' }
    foreach ($text in $expected) { if (-not $build.Text.Contains($text)) { $problems += "the output lacks: $text" } }
    if (-not $MayBeStale -and (Test-Path $outputs)) {
        $made = @(Get-ChildItem $outputs -Recurse -Include *.apk, *.aab | Where-Object FullName -NotMatch '\\debug\\')
        if ($made) { $problems += "it made $($made.Name -join ', ')" }
    }
    if ($problems) { $problems += "log: $($build.Text)" }
    Write-Result $name $problems
}

$before = @{}
foreach ($name in $names + 'CHECK_PASSWORD', 'ANDROID_USER_HOME') { $before[$name] = [Environment]::GetEnvironmentVariable($name) }
try {
    # Only files Git tracks or would track, so never the owner's settings or keys.
    New-Item -ItemType Directory $copy | Out-Null
    Push-Location $android
    try { $files = git ls-files --cached --others --exclude-standard } finally { Pop-Location }
    foreach ($file in $files) {
        $from = Join-Path $android $file
        if (-not (Test-Path -LiteralPath $from)) { continue }
        $to = Join-Path $copy $file
        New-Item -ItemType Directory -Force (Split-Path $to) | Out-Null
        Copy-Item -LiteralPath $from $to
    }
    $sdk = Get-Content (Join-Path $android 'local.properties') | Where-Object { $_ -match '^sdk\.dir=' }
    [IO.File]::WriteAllLines((Join-Path $copy 'local.properties'), [string[]]$sdk)
    $sdkPath = ($sdk -replace '^sdk\.dir=') -replace '\\(.)', '$1'
    $apksigner = Join-Path $sdkPath 'build-tools\36.0.0\apksigner.bat'
    # Gives the copy a debug key of its own.
    $env:ANDROID_USER_HOME = Join-Path $work 'android-home'
    New-Item -ItemType Directory $env:ANDROID_USER_HOME | Out-Null

    $random = [guid]::NewGuid().ToString('N')
    $secrets = " a\#=:!`$x $random ", "b`${x} $random"
    $a = New-Key 'a.p12' 'key-a' $secrets[0] 'CN=Test A'
    $b = New-Key 'b.p12' 'key-b' $secrets[1] 'CN=Test B'
    $printA = Get-KeyFingerprint $a
    $printB = Get-KeyFingerprint $b
    if ($printA -eq $printB -or 'none' -in $printA, $printB) { throw "The test keys can't be told apart." }
    Set-Signing $null

    # Neither of the first two groups cleans between builds.
    if ($Group -eq 'file') {
        Write-Host 'Signing from the settings file'
        Test-Refused 'no settings' 'Selected source: none'
        Write-Settings $a
        Test-Signed 'settings file created, with key A' $printA
        Test-Signed 'the same again' $printA -Reused
        Remove-Settings
        Test-Refused 'settings removed after a good build' 'Selected source: none' -MayBeStale
        Write-Settings $a
        Test-Signed 'file A restored' $printA
        Write-Settings $b
        Test-Signed 'file changed to key B' $printB
        # The same path, password and alias as before, but another key.
        Remove-Item $b.ORDERPAD_KEYSTORE
        $b = New-Key 'b.p12' 'key-b' $secrets[1] 'CN=Test B2'
        Test-Signed 'keystore B replaced by a new key' (Get-KeyFingerprint $b)
    }

    if ($Group -eq 'environment') {
        Write-Host 'Signing from the environment'
        Set-Signing $b
        Test-Signed 'environment B alone' $printB
        Write-Settings $a
        Test-Signed 'environment B over file A' $printB
        Set-Signing $null
        Test-Signed 'environment cleared, leaving file A' $printA
        [IO.File]::WriteAllText($settings, 'ORDERPAD_KEYSTORE=C:\users\me')
        Set-Signing $b
        Test-Signed 'environment B over a malformed file' $printB
    }

    if ($Group -eq 'refusals') {
        Write-Host 'Refusals'
        Test-Refused 'aggregate and unqualified tasks' 'Selected source: none' 'assemble', 'bundle', 'packageReleaseUniversalApk'
        foreach ($name in $names) {
            Write-Settings (Edit-Key $a @{ $name = $null })
            Test-Refused "file without $name" 'Selected source: android/keystore.properties', "Missing: $name"
        }
        Write-Settings $a
        foreach ($name in $names) {
            Set-Signing (Edit-Key $b @{ $name = $null })
            Test-Refused "environment without $name, over file A" 'Selected source: environment', "Missing: $name"
        }
        Set-Signing (Edit-Key $b @{ ORDERPAD_KEY_PASSWORD = '  ' })
        Test-Refused 'blank environment variable, over file A' 'Selected source: environment', 'Missing: ORDERPAD_KEY_PASSWORD'
        Set-Signing $null

        $wrong = [ordered]@{
            'missing keystore' = @{ ORDERPAD_KEYSTORE = "$work/none.p12" }, "doesn't name a readable file"
            'a folder as keystore' = @{ ORDERPAD_KEYSTORE = $work }, "doesn't name a readable file"
            'impossible keystore path' = @{ ORDERPAD_KEYSTORE = 'C:Users<me>?.p12' }, "doesn't name a readable file"
            'wrong keystore password' = @{ ORDERPAD_KEYSTORE_PASSWORD = $secrets[1] }, "The keystore can't be opened"
            'wrong key password' = @{ ORDERPAD_KEY_PASSWORD = $secrets[1] }, "The private key can't be opened"
            'unknown alias' = @{ ORDERPAD_KEY_ALIAS = 'nobody' }, 'no private key named by ORDERPAD_KEY_ALIAS'
        }
        foreach ($name in $wrong.Keys) {
            Write-Settings (Edit-Key $a $wrong[$name][0])
            Test-Refused $name $wrong[$name][1]
        }
        Write-Settings (New-Key 'upload.p12' 'upload' $secrets[0] 'CN=Android Debug, O=Android, C=US')
        Test-Refused 'a debug key under another name' 'This is an Android debug key'

        [IO.File]::WriteAllText($settings, 'ORDERPAD_KEYSTORE=C:\users\me')
        Test-Refused 'malformed file' "can't be read as a properties file"
        $build = Invoke-Gradle 'help', ':app:signingReport', ':app:assembleDebug'
        $debug = Get-ApkSigner (Join-Path $outputs 'apk\debug\app-debug.apk')
        $problems = @()
        if ($build.Failed) { $problems += $build.Text }
        if (-not ($debug -match 'CN=Android Debug')) { $problems += 'the debug APK lacks the debug key' }
        Write-Result 'debug build and signing report with a malformed file' $problems
        Write-Settings (Edit-Key $a @{ ORDERPAD_KEYSTORE = 'C:Users<me>?.p12' })
        $build = Invoke-Gradle 'help', ':app:signingReport'
        Write-Result 'signing report with an impossible path' $(if ($build.Failed) { $build.Text })
    }
} finally {
    foreach ($name in $before.Keys) { [Environment]::SetEnvironmentVariable($name, $before[$name]) }
    # Gradle can hold a file for a moment after a build.
    for ($try = 0; (Test-Path $work) -and $try -lt 5; $try++) {
        cmd /c "rd /s /q `"\\?\$work`" 2>nul" # Some paths inside are too long for Remove-Item.
        if (Test-Path $work) { Start-Sleep 1 }
    }
    if (Test-Path $work) { Write-Warning "Delete $work, which holds the throwaway keys." }
}
if ($script:failures) { Write-Host "$($script:failures) failed" -ForegroundColor Red; exit 1 }
Write-Host 'All passed'
