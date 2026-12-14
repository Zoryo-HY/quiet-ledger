# QuietLedger build script (ASCII only, safe for Windows PowerShell 5.1 / pwsh 7)
# Usage:  ./build.ps1     optional env: ANDROID_SDK_ROOT, JAVA_HOME

$ErrorActionPreference = "Stop"

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = "C:\Users\24644\AndroidDev"

if (-not $env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT = "$root\sdk" }
if (-not $env:JAVA_HOME) {
    $jdkDir = Get-ChildItem "$root\jdk" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdkDir) { $env:JAVA_HOME = $jdkDir.FullName }
}
if (-not $env:JAVA_HOME) { throw "JAVA_HOME not found" }
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

$sdk = $env:ANDROID_SDK_ROOT
$bt = "$sdk\build-tools\34.0.0"
$androidJar = "$sdk\platforms\android-34\android.jar"
$out = "$proj\build"

foreach ($p in @($androidJar, "$bt\aapt2.exe", "$bt\zipalign.exe", "$bt\apksigner.bat")) {
    if (-not (Test-Path $p)) { throw "missing build component: $p" }
}

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$out\gen", "$out\classes", "$out\dex" | Out-Null

Write-Host "[1/6] compile resources"
& "$bt\aapt2.exe" compile --dir "$proj\res" -o "$out\res.zip"

Write-Host "[2/6] link resources"
& "$bt\aapt2.exe" link -o "$out\unsigned.apk" -I $androidJar --manifest "$proj\AndroidManifest.xml" --java "$out\gen" --min-sdk-version 26 --target-sdk-version 34 "$out\res.zip"
if (-not (Test-Path "$out\unsigned.apk")) { throw "aapt2 link failed" }

Write-Host "[3/6] compile java"
$srcs = @()
$srcs += (Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += (Get-ChildItem "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -nowarn -source 8 -target 8 -classpath $androidJar -d "$out\classes" $srcs

Write-Host "[4/6] dex"
& jar cf "$out\classes.jar" -C "$out\classes" .
& "$bt\d8.bat" --lib $androidJar --min-api 26 --output "$out\dex" "$out\classes.jar"
if (-not (Test-Path "$out\dex\classes.dex")) { throw "d8 failed" }

Write-Host "[5/6] merge dex"
python "$proj\tools\merge_dex.py" "$out\unsigned.apk" "$out\dex\classes.dex" "$out\merged.apk"
if (-not (Test-Path "$out\merged.apk")) { throw "merge failed" }

Write-Host "[6/6] align and sign"
& "$bt\zipalign.exe" -f 4 "$out\merged.apk" "$out\aligned.apk"

$ks = "$out\key.jks"
& keytool -genkeypair -keystore $ks -alias quietledger -keyalg RSA -keysize 2048 -validity 10000 -storepass quietledger -keypass quietledger -dname "CN=QuietLedger,OU=Personal,O=Zoryo,L=Jiaozuo,C=CN" | Out-Null

& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:quietledger --key-pass pass:quietledger --out "$proj\QuietLedger-v1.0.apk" "$out\aligned.apk"
& "$bt\apksigner.bat" verify --print-certs "$proj\QuietLedger-v1.0.apk"

Write-Host ""
Write-Host "DONE -> $proj\QuietLedger-v1.0.apk"