param([string]$Ver = "1.0", [int]$Code = 0)

# QuietLedger build script (ASCII only, safe for Windows PowerShell 5.1 / pwsh 7)
# Usage:  ./build.ps1              build 1.0
#         ./build.ps1 -Ver 1.1     build a new version
#         ./build.ps1 -Ver 1.6 -Code 10601   same name, higher versionCode
#                (use with reupload.ps1 to replace an existing release silently)
# optional env: ANDROID_SDK_ROOT, JAVA_HOME

$ErrorActionPreference = "Stop"

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = "C:\Users\24644\AndroidDev"
$ver = $Ver
$vp = $ver.Split('.')
# major*10000 + minor*1000 + patch：patch 有 999 的空间，不会像 x.y.9 之后那样和手工指定的
# versionCode 撞车（1.6.1 那阵用的是 x.y*100，只能容纳一位 patch，已经出过一次冲突）
$vcode = [int]$vp[0] * 10000 + [int]$vp[1] * 1000
if ($vp.Length -gt 2) { $vcode = $vcode + [int]$vp[2] }
if ($Code -gt 0) {
    if ($Code -le $vcode) { throw "Code must be greater than the one derived from Ver ($vcode), got $Code" }
    $vcode = $Code
}

# 版本号只能往上走，绝不能回调。
# 踩过的坑：v1.9.1 是手工抬到 19011 发的，下一版按公式推出来是 19002——发出去手机上装不上，
# 系统当成降级直接拒绝。所以这里记一份已发出的最大号，推算值不够就自动往上顶一位。
$codeFile = Join-Path (Split-Path -Parent $proj) "dist\version-code.txt"
$lastCode = 0
if (Test-Path -LiteralPath $codeFile) {
    $raw = Get-Content -LiteralPath $codeFile -Raw -ErrorAction SilentlyContinue
    if ($raw) { [int]::TryParse($raw.Trim(), [ref]$lastCode) | Out-Null }
}
if ($lastCode -ge $vcode -and $Code -le 0) {
    Write-Host ("    versionCode 自动上顶：" + $vcode + " -> " + ($lastCode + 1) + "（上次发出的是 " + $lastCode + "）")
    $vcode = $lastCode + 1
}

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
# 版本号必须写进 manifest 本身：aapt2 的 --version-code/--version-name 不会覆盖
# manifest 里已经写死的值，之前就是这么把 1.1 打成了 1.0。
$mf = [System.IO.File]::ReadAllText((Join-Path $proj "AndroidManifest.xml"), [System.Text.Encoding]::UTF8)
$mf = $mf -replace 'android:versionCode="[0-9]+"', ('android:versionCode="' + $vcode + '"')
$mf = $mf -replace 'android:versionName="[^"]*"', ('android:versionName="' + $ver + '"')
$mfOut = Join-Path $out "AndroidManifest.xml"
[System.IO.File]::WriteAllText($mfOut, $mf, (New-Object System.Text.UTF8Encoding($false)))
& "$bt\aapt2.exe" link -o "$out\unsigned.apk" -I $androidJar --manifest $mfOut --java "$out\gen" --min-sdk-version 26 --target-sdk-version 34 "$out\res.zip"
if (-not (Test-Path "$out\unsigned.apk")) { throw "aapt2 link failed" }

Write-Host "[3/6] compile java"
$srcs = @()
$srcs += (Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += (Get-ChildItem "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -nowarn -source 8 -target 8 -classpath $androidJar -d "$out\classes" $srcs
# 必须查退出码：javac 报错时仍然会返回，后面几步照跑，最后打出一个「签名成功」的
# 半截 APK（缺 class）。这种包装上去会直接崩，而构建日志看上去是绿的。
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] dex"
& jar cf "$out\classes.jar" -C "$out\classes" .
& "$bt\d8.bat" --lib $androidJar --min-api 26 --output "$out\dex" "$out\classes.jar"
if (-not (Test-Path "$out\dex\classes.dex")) { throw "d8 failed" }

Write-Host "[5/6] merge dex"
python "$proj\tools\merge_dex.py" "$out\unsigned.apk" "$out\dex\classes.dex" "$out\merged.apk"
if (-not (Test-Path "$out\merged.apk")) { throw "merge failed" }

Write-Host "[6/6] align and sign"
& "$bt\zipalign.exe" -f 4 "$out\merged.apk" "$out\aligned.apk"

# 签名密钥必须跨版本固定，否则新包盖不上旧包。
# 密钥放在 build 目录之外，不随清理丢失，也不提交到仓库。
$ksDir = Join-Path $proj "keystore"
$ks = Join-Path $ksDir "quietledger.jks"
$ksPass = if ($env:QL_KS_PASS) { $env:QL_KS_PASS } else { "quietledger" }

if (-not (Test-Path $ks)) {
    New-Item -ItemType Directory -Force -Path $ksDir | Out-Null
    & keytool -genkeypair -keystore $ks -alias quietledger -keyalg RSA -keysize 2048 -validity 10000 -storepass $ksPass -keypass $ksPass -dname "CN=QuietLedger,OU=Personal,O=Zoryo,L=Jiaozuo,C=CN" | Out-Null
    Write-Host "    new signing key created at $ks"
}

& "$bt\apksigner.bat" sign --ks $ks --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" --out "$proj\QuietLedger-v$ver.apk" "$out\aligned.apk"
& "$bt\apksigner.bat" verify --print-certs "$proj\QuietLedger-v$ver.apk"

Write-Host ""
$badging = & "$bt\aapt2.exe" dump badging "$proj\QuietLedger-v$ver.apk" 2>&1 | Out-String
if ($badging -notmatch "versionName='$ver'") { throw "versionName not baked into apk (expected $ver)" }
if ($badging -notmatch "versionCode='$vcode'") { throw "versionCode not baked into apk (expected $vcode)" }
Write-Host "verified: versionName=$ver versionCode=$vcode"
Write-Host "DONE -> $proj\QuietLedger-v$ver.apk"

# 打包成功才记下这个号，失败不写——免得把一个没发出去的号当成基线，把后面全顶高。
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $codeFile) | Out-Null
Set-Content -LiteralPath $codeFile -Value $vcode -Encoding utf8 -NoNewline