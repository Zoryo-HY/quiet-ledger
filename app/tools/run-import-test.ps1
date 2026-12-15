# 账单解析的桌面自测。不需要手机、不需要 Android SDK，只用到 JDK。
# 用法：pwsh -NoProfile -ExecutionPolicy Bypass -File .\app\tools\run-import-test.ps1
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$app = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$src = Join-Path $app 'src\com\zoryo\quietledger'
$out = Join-Path $app 'build\tcls'

$javac = (Get-ChildItem 'C:\Users\24644\AndroidDev\jdk\*\bin\javac.exe' | Select-Object -First 1).FullName
$java = Join-Path (Split-Path $javac) 'java.exe'
if (-not $javac) { throw '没找到 javac，检查 C:\Users\24644\AndroidDev\jdk' }

New-Item -ItemType Directory -Force -Path $out | Out-Null
Remove-Item (Join-Path $out '*.class') -Force -ErrorAction SilentlyContinue

# Ledger 是 SQLiteOpenHelper，PC 上编不了，用 tools\stub 下的同名桩代替（不进 APK）
& $javac -encoding UTF-8 -nowarn -d $out `
    (Join-Path $src 'Import.java') `
    (Join-Path $src 'Xlsx.java') `
    (Join-Path $src 'Rules.java') `
    (Join-Path $app 'tools\stub\com\zoryo\quietledger\Ledger.java') `
    (Join-Path $app 'tools\TestImport.java')
if ($LASTEXITCODE -ne 0) { throw '编译失败' }

# 测试里的样本路径是相对仓库根写的，所以工作目录必须在根上
Push-Location (Join-Path $app '..')
try {
    & $java "-Dfile.encoding=UTF-8" -cp $out TestImport
    exit $LASTEXITCODE
} finally {
    Pop-Location
}