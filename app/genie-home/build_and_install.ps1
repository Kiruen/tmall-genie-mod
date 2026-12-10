$ErrorActionPreference = "Stop"

$proj = "C:\Projects\Capable\tmall-genie-mod\app\genie-home"
$build = "$proj\build"
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$androidJar = "$sdk\platforms\android-30\android.jar"
$bt = "$sdk\build-tools\34.0.0"

# Auto-detect USB serial first, fall back to wireless ADB
$adbOut = (adb devices) -join "`n"
if ($adbOut -match "55LVBYMRRWFEVGSK\s+device") {
    $device = "55LVBYMRRWFEVGSK"
} else {
    $device = "192.168.0.135:5555"
    adb connect $device | Out-Null
}
Write-Host "Target device: $device"

New-Item -ItemType Directory -Force -Path "$build\classes", "$build\dex" | Out-Null

# 1. Compile Java (source/target 8 for Android 8.1)
Remove-Item -Recurse -Force "$build\classes\*","$build\dex\*" -ErrorAction SilentlyContinue
$javaFiles = Get-ChildItem -Path "$proj\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
javac -source 8 -target 8 -encoding UTF-8 -classpath $androidJar -d "$build\classes" @javaFiles

# 2. Convert to DEX
$classFiles = Get-ChildItem -Path "$build\classes" -Recurse -Filter "*.class" | ForEach-Object { $_.FullName }
& "$bt\d8.bat" --min-api 24 --lib $androidJar --output "$build\dex" @classFiles

# 3. Compile res & link manifest into base APK
& "$bt\aapt2.exe" compile --dir "$proj\res" -o "$build\res.zip"
& "$bt\aapt2.exe" link -o "$build\unsigned.apk" -I $androidJar --manifest "$proj\AndroidManifest.xml" --min-sdk-version 24 --target-sdk-version 27 "$build\res.zip"

# 4. Add classes.dex into APK
python -c "import zipfile; z = zipfile.ZipFile(r'$build\unsigned.apk', 'a'); z.write(r'$build\dex\classes.dex', 'classes.dex'); z.close()"

# 5. Align
& "$bt\zipalign.exe" -f 4 "$build\unsigned.apk" "$build\aligned.apk"

# 6. Debug keystore & sign
$ks = "$proj\debug.keystore"
if (-not (Test-Path $ks)) {
    keytool -genkeypair -v -keystore $ks -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=GenieHome,O=Capable,C=CN" | Out-Null
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android --out "$build\genie-home.apk" "$build\aligned.apk"

Write-Host "APK built: $build\genie-home.apk ($((Get-Item "$build\genie-home.apk").Length) bytes)"

# 7. Install, set default home launcher & re-enable NavBarService
adb -s $device install -r -g "$build\genie-home.apk"
adb -s $device shell "cmd package set-home-activity com.capable.geniehome/.MainActivity"
adb -s $device shell "am force-stop com.capable.geniehome; am start -n com.capable.geniehome/.MainActivity"
Start-Sleep -Seconds 1
adb -s $device shell "settings put secure enabled_accessibility_services com.capable.geniehome/com.capable.geniehome.NavBarService; settings put secure accessibility_enabled 1"
Start-Sleep -Seconds 2
cmd /c "adb -s $device exec-out screencap -p > C:\Projects\Capable\tmall-genie-mod\docs\genie-home-screen.png"
Write-Host "Screenshot saved."
