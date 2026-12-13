# Builds the Android app, installs it on the connected device or emulator,
# runs the engine self-check there and fails unless every step passes.
#   .\android\build.ps1            build + install + check
#   .\android\build.ps1 -NoDevice  build only
#   .\android\build.ps1 -Serial emulator-5556   use this device when several are connected
param([switch]$NoDevice, [string]$Serial)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) { throw 'Android Studio JDK not found.' }

$sdkLine = Get-Content (Join-Path $root 'local.properties') -ErrorAction SilentlyContinue | Where-Object { $_ -like 'sdk.dir=*' }
if (-not $sdkLine) {
    $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    "sdk.dir=$($sdk -replace '\\', '\\' -replace ':', '\:')" | Set-Content -Encoding ascii (Join-Path $root 'local.properties')
} else {
    $sdk = ($sdkLine -replace '^sdk.dir=', '') -replace '\\:', ':' -replace '\\\\', '\'
}
$adb = Join-Path $sdk 'platform-tools\adb.exe'

# Without the GIF converter the app would quietly save GIF posts as video.
& (Join-Path $root '..\.venv\Scripts\python.exe') (Join-Path $root 'ffmpeg\build.py') --check
if ($LASTEXITCODE -ne 0) { throw 'The GIF converter is missing or differs; see android\ffmpeg\README.md.' }

& (Join-Path $root 'gradlew.bat') -p $root testDebugUnitTest assembleDebug --console=plain -q
if ($LASTEXITCODE -ne 0) { throw "Build failed ($LASTEXITCODE)." }
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
"Built: $apk ($([math]::Round((Get-Item $apk).Length / 1MB, 1)) MB)"
if ($NoDevice) { return }

$devices = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if (-not $Serial) {
    if ($devices.Count -ne 1) { throw "Expected exactly one connected device, found $($devices.Count). Pass -Serial." }
    $Serial = ($devices[0] -split "`t")[0]
}
& $adb -s $Serial install -r $apk | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Install failed.' }
& $adb -s $Serial logcat -c
& $adb -s $Serial shell am force-stop app.luvbox
Start-Sleep -Seconds 2
# The phone may answer with a warning (the screen was already in front). That is no failure:
# the app runs the check either way, and the wait below fails if no result comes.
$ErrorActionPreference = 'Continue'
& $adb -s $Serial shell am start -S -n app.luvbox/.MainActivity --ez check true 2>&1 | Out-Null
$ErrorActionPreference = 'Stop'

$deadline = (Get-Date).AddSeconds(90)
$line = $null
do {
    Start-Sleep -Seconds 2
    $line = & $adb -s $Serial logcat -d -s LuvBoxEngine:I | Where-Object { $_ -match 'LuvBoxEngine: (check|error) ' } | Select-Object -Last 1
} while (-not $line -and (Get-Date) -lt $deadline)
if (-not $line) { throw 'The engine check did not report within 90 seconds.' }
if ($line -match 'LuvBoxEngine: error (.*)$') { throw "Engine error: $($Matches[1])" }
$rows = ($line -replace '^.*LuvBoxEngine: check ', '') | ConvertFrom-Json
$failed = 0
foreach ($row in $rows) {
    $mark = if ($row.ok) { 'PASS' } else { $failed++; 'FAIL' }
    "{0}  {1} ({2} ms)`n      {3}" -f $mark, $row.step, $row.ms, $row.value
}
if ($failed) { throw "$failed engine check step(s) failed." }
"Engine check: all $($rows.Count) steps passed."
