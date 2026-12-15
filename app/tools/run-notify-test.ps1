# 通知解析的桌面自测。不需要手机、不需要 Android SDK，只用到 JDK。
# 用法：pwsh -NoProfile -ExecutionPolicy Bypass -File .\app\tools\run-notify-test.ps1
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$app = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$src = Join-Path $app 'src\com\zoryo\quietledger'
$out = Join-Path $app 'build\ntcls'

$javac = (Get-ChildItem 'C:\Users\24644\AndroidDev\jdk\*\bin\javac.exe' | Select-Object -First 1).FullName
$java = Join-Path (Split-Path $javac) 'java.exe'
if (-not $javac) { throw '没找到 javac，检查 C:\Users\24644\AndroidDev\jdk' }

New-Item -ItemType Directory -Force -Path $out | Out-Null
Remove-Item (Join-Path $out '*.class') -Force -ErrorAction SilentlyContinue

# 只编纯 Java 的三个文件：Notify 不 import android.*，才能在 PC 上直接跑
& $javac -encoding UTF-8 -d $out `
    (Join-Path $src 'Notify.java') `
    (Join-Path $src 'Rules.java') `
    (Join-Path $app 'tools\TestNotify.java')
if ($LASTEXITCODE -ne 0) { throw '编译失败' }

& $java "-Dfile.encoding=UTF-8" -cp $out TestNotify (Join-Path $app 'tools\fixtures\notify.txt')
exit $LASTEXITCODE