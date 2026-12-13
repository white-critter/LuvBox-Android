# Builds the app as it is released: LuvBox.apk, signed with the key kept in this
# Windows account (android\release_key.ps1), and its checksum file, in android\release.
#   .\android\release.ps1                         build and sign
#   .\android\release.ps1 -Serial emulator-5556   also install it on that device
#
# Nothing here publishes anything. The signing key is never read out: the
# signing tool asks Windows to sign with it.
param([string]$Serial, [string]$KeyName = 'LuvBoxAndroidSigning')

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$project = Split-Path $root -Parent
$python = Join-Path $project '.venv\Scripts\python.exe'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) { throw 'Android Studio JDK not found.' }

$sdkLine = Get-Content (Join-Path $root 'local.properties') -ErrorAction SilentlyContinue | Where-Object { $_ -like 'sdk.dir=*' }
if (-not $sdkLine) { throw 'Run android\build.ps1 once first: it records where the Android SDK is.' }
$sdk = ($sdkLine -replace '^sdk.dir=', '') -replace '\\:', ':' -replace '\\\\', '\'
$tools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1
$signer = Join-Path $tools.FullName 'lib\apksigner.jar'
if (-not (Test-Path $signer)) { throw 'The Android signing tool was not found in the SDK.' }

# The key must be the one every released version was signed with.
$isTest = $KeyName -ne 'LuvBoxAndroidSigning'
$mark = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root 'release_key.ps1') -Check -Name $KeyName
if ($LASTEXITCODE -ne 0 -or -not $mark) { throw 'The signing key is not in this Windows account. A release cannot be built here.' }
$trusted = (Get-Content (Join-Path $root 'release-key.sha256') -Raw).Trim()
if (-not $isTest -and $mark -ne $trusted) { throw 'The key in this Windows account is not the release key.' }

# Android Studio's Java cannot reach the Windows key store; another Java on this PC can.
$java = $null
$candidates = @()
foreach ($place in @((Join-Path $env:USERPROFILE '.jdks'), 'C:\Program Files\Eclipse Adoptium', 'C:\Program Files\Java', 'C:\Program Files\Microsoft')) {
    if (Test-Path $place) { $candidates += Get-ChildItem $place -Directory | ForEach-Object { Join-Path $_.FullName 'bin\java.exe' } }
}
foreach ($candidate in $candidates) {
    if (-not (Test-Path $candidate)) { continue }
    # Through cmd: an old Java answers on its error stream, which would stop this script.
    $modules = & cmd /c "`"$candidate`" --list-modules 2>nul"
    if ($LASTEXITCODE -eq 0 -and ($modules -match '^jdk\.crypto\.mscapi@')) { $java = $candidate; break }
}
if (-not $java) { throw 'No Java that can use the Windows key store was found (a JDK 11 or newer with jdk.crypto.mscapi).' }

& $python (Join-Path $project 'tools\check_wording.py')
if ($LASTEXITCODE -ne 0) { throw 'The wording check failed.' }
# With the desktop project beside this one, the engine here must be its engine.
if (Test-Path (Join-Path (Split-Path $project -Parent) 'LuvBox\luvbox')) {
    & $python (Join-Path $project 'tools\sync_engine.py') --check
    if ($LASTEXITCODE -ne 0) { throw 'The engine differs from the desktop program''s; run tools\sync_engine.py.' }
}
& $python (Join-Path $root 'ffmpeg\build.py') --check
if ($LASTEXITCODE -ne 0) { throw 'The GIF converter is missing or differs; see android\ffmpeg\README.md.' }

$version = (Get-Content (Join-Path $root 'version.txt') -Raw).Trim()
& (Join-Path $root 'gradlew.bat') -p $root testDebugUnitTest assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) { throw "Build failed ($LASTEXITCODE)." }
$unsigned = Join-Path $root 'app\build\outputs\apk\release\app-release-unsigned.apk'
if (-not (Test-Path $unsigned)) { throw 'The build left no release file.' }

$out = Join-Path $root 'release'
New-Item -ItemType Directory -Force $out | Out-Null
$name = if ($isTest) { 'LuvBox-test-signed.apk' } else { 'LuvBox.apk' }
$apk = Join-Path $out $name
# Signed under another name first: the release file exists only once it has been checked.
$pending = Join-Path $out 'pending-signature.apk'
Remove-Item $apk, $pending, "$pending.idsig" -ErrorAction SilentlyContinue
if (-not $isTest) { Get-ChildItem $out -Filter 'SHA256-*.txt' | Remove-Item }
# The store has no password; the tool insists on being given one.
& $java -jar $signer sign --ks NONE --ks-type Windows-MY --ks-key-alias $KeyName `
    --ks-pass pass:unused --key-pass pass:unused --out $pending $unsigned
if ($LASTEXITCODE -ne 0) { Remove-Item $pending -ErrorAction SilentlyContinue; throw 'Signing failed.' }
Remove-Item "$pending.idsig" -ErrorAction SilentlyContinue
$report = & $java -jar $signer verify --print-certs $pending
$verified = $LASTEXITCODE -eq 0
$signed = @($report | Where-Object { $_ -match 'certificate SHA-256 digest: ([0-9a-f]{64})' } | ForEach-Object { $Matches[1] })
if (-not $verified -or $signed.Count -ne 1 -or $signed[0] -ne $mark) {
    Remove-Item $pending -ErrorAction SilentlyContinue
    throw 'The signed file does not verify, or is not signed with the expected key alone.'
}
Move-Item $pending $apk

$hash = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()
if (-not $isTest) {
    [System.IO.File]::WriteAllText((Join-Path $out "SHA256-$version.txt"), "$hash  LuvBox.apk`n", (New-Object System.Text.UTF8Encoding($false)))
}
"Built: $apk"
"Version $version, $([math]::Round((Get-Item $apk).Length / 1MB, 1)) MB, SHA-256 $hash"

if ($Serial) {
    $adb = Join-Path $sdk 'platform-tools\adb.exe'
    & $adb -s $Serial install -r $apk
    if ($LASTEXITCODE -ne 0) { throw 'Install failed (a copy signed with another key must be removed first).' }
}
