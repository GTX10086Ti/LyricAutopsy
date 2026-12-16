# Ticket 08 screenshot matrix. Run from repo root with JAVA_HOME/ANDROID_HOME set.
# Required: 384dp/360dp/320dp at 320dpi => physical 768x1366, 720x1280, 640x1136.
# Light + dark, 1.0x + 1.3x font, four states, clean self-describing filenames.
$ErrorActionPreference = "Stop"
$adb = "C:/LAENV/android-sdk/platform-tools/adb.exe"
$repo = "C:/code/LyricAutopsy"
$serial = "127.0.0.1:16384"
$testClass = "com.lyricautopsy.app.library.Ticket08ScreenshotTest#captureS202SameTimestampPairing,com.lyricautopsy.app.library.Ticket08ScreenshotTest#captureS203AdjacentUntimedPairing,com.lyricautopsy.app.library.Ticket08ScreenshotTest#captureS208RecoverablePairingError,com.lyricautopsy.app.library.Ticket08ScreenshotTest#captureS306PreviewUsesOriginalIntervalOnly"

& $adb connect $serial | Out-Null
$dest = Join-Path (Split-Path $repo -Parent) "LA_screenshot/docs/plans/bilingual-import/evidence/ticket-08"

function Restore-Device {
    & $adb -s $serial shell wm size reset | Out-Null
    & $adb -s $serial shell wm density reset | Out-Null
    & $adb -s $serial shell settings put system font_scale 1.0 | Out-Null
    & $adb -s $serial shell cmd uimode night yes | Out-Null
}

# Start from a clean capture folder; the test also removes stale MediaStore rows.
& $adb -s $serial shell "rm -f /sdcard/Download/lyric-ticket-08-evidence/*" | Out-Null
if (Test-Path $dest) {
    Get-ChildItem -Path $dest -File | Where-Object { $_.Name -like "*.png" } | ForEach-Object { Remove-Item -LiteralPath $_.FullName -Force }
}
New-Item -ItemType Directory -Force -Path $dest | Out-Null

$configs = @(
    @{ size = "768x1366"; font = "1.0"; night = "no" },
    @{ size = "768x1366"; font = "1.3"; night = "no" },
    @{ size = "768x1366"; font = "1.0"; night = "yes" },
    @{ size = "768x1366"; font = "1.3"; night = "yes" },
    @{ size = "720x1280"; font = "1.0"; night = "no" },
    @{ size = "720x1280"; font = "1.3"; night = "no" },
    @{ size = "720x1280"; font = "1.0"; night = "yes" },
    @{ size = "720x1280"; font = "1.3"; night = "yes" },
    @{ size = "640x1136"; font = "1.0"; night = "no" },
    @{ size = "640x1136"; font = "1.3"; night = "no" },
    @{ size = "640x1136"; font = "1.0"; night = "yes" },
    @{ size = "640x1136"; font = "1.3"; night = "yes" }
)

Push-Location $repo
$env:JAVA_HOME = "C:/LAENV/jdk-17"
$env:ANDROID_HOME = "C:/LAENV/android-sdk"
$env:GRADLE_USER_HOME = "C:/LAENV/gradle"
$env:ANDROID_SERIAL = $serial

try {
    foreach ($cfg in $configs) {
        & $adb -s $serial shell wm size $($cfg.size) | Out-Null
        & $adb -s $serial shell wm density 320 | Out-Null
        & $adb -s $serial shell settings put system font_scale $($cfg.font) | Out-Null
        if ($cfg.night -eq "yes") { & $adb -s $serial shell cmd uimode night yes | Out-Null }
        else { & $adb -s $serial shell cmd uimode night no | Out-Null }
        Write-Host "Capturing $($cfg.size) @320dpi font=$($cfg.font) night=$($cfg.night)"
        .\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$testClass"
        if ($LASTEXITCODE -ne 0) { throw "Screenshot capture failed at $($cfg.size) font=$($cfg.font) night=$($cfg.night)" }
    }
} finally {
    Restore-Device
    & $adb -s $serial pull "/sdcard/Download/lyric-ticket-08-evidence/." $dest 2>$null | Out-Null
    Pop-Location
}

Write-Host "Restored wm size reset / density reset / font 1.0 / night yes and pulled screenshots to $dest"
