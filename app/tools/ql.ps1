# 无感记账 · 常用命令集
#
# 存在的理由：这个工程不用 Gradle，build/release/自测全靠手拼命令行。
# 手拼一次错一次（versionCode 校验、控制台乱码、stub 漏方法），所以收进这里。
#
# 用法：
#   pwsh -NoProfile -ExecutionPolicy Bypass -File ql.ps1 <命令> [参数]
#
#   ql.ps1 test                      跑四套桌面自测（通知 / 账单 / 数据库迁移 / 备份契约）
#   ql.ps1 build 1.8.3               编译，versionCode 自动按规则算好
#   ql.ps1 release 1.8.3 "更新说明"  发版（要求更新日志里已有 ### v1.8.3 段）
#   ql.ps1 status                    当前版本 / git 状态 / 线上最新 release
#   ql.ps1 shot [文件名]             截当前整个桌面到 _shot\，我读文件比截图循环快
#   ql.ps1 adb <参数...>             透传 adb（devices / install / shell input tap ...）
#   ql.ps1 phone                     手机快速检查：设备、当前前台 Activity、版本号

param(
    [Parameter(Position = 0)][string]$Cmd = "status",
    [Parameter(Position = 1, ValueFromRemainingArguments = $true)][string[]]$Rest
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$Root   = "C:\Users\24644\Doubao\chats\2026-12-14\new-chat"
$App    = Join-Path $Root "app"
$Tools  = Join-Path $App "tools"
$Adb    = "C:\Users\24644\AndroidDev\sdk\platform-tools\adb.exe"
$Git    = "C:\Program Files\Git\cmd\git.exe"
$Gh     = "C:\Program Files\GitHub CLI\gh.exe"
$Py     = "C:\Users\24644\AppData\Local\Python\bin\python.exe"

# versionCode 规则：major*10000 + minor*1000 + patch，build.ps1 要求严格大于推算值，所以 +1
function Get-VCode([string]$ver) {
    $p = $ver.Split(".")
    while ($p.Count -lt 3) { $p += "0" }
    $base = [int]$p[0] * 10000 + [int]$p[1] * 1000 + [int]$p[2]
    return $base + 1
}

switch ($Cmd) {

    "test" {
        Write-Host "== 通知解析 ==" -ForegroundColor Cyan
        Push-Location $Root
        try {
            & pwsh -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Tools "run-notify-test.ps1")
            if ($LASTEXITCODE -ne 0) { throw "通知解析自测失败" }
            Write-Host "`n== 账单解析 ==" -ForegroundColor Cyan
            & pwsh -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Tools "run-import-test.ps1")
            if ($LASTEXITCODE -ne 0) { throw "账单解析自测失败" }
            Write-Host "`n== 数据库迁移 ==" -ForegroundColor Cyan
            & pwsh -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Tools "run-migrate-test.ps1")
            if ($LASTEXITCODE -ne 0) { throw "数据库迁移自测失败" }
            Write-Host "`n== 备份字段契约 ==" -ForegroundColor Cyan
            & $Py (Join-Path $Tools "backup_test.py")
            if ($LASTEXITCODE -ne 0) { throw "备份字段契约检查失败" }
        } finally { Pop-Location }
        Write-Host "`n四套自测都过了。" -ForegroundColor Green
    }

    "build" {
        $ver = $Rest[0]
        if (-not $ver) { throw "用法：ql.ps1 build <版本号>，例如 1.8.3" }
        $code = Get-VCode $ver
        Write-Host "编译 v$ver (code $code)" -ForegroundColor Cyan
        Push-Location $App
        try {
            & pwsh -NoProfile -ExecutionPolicy Bypass -File ".\build.ps1" -Ver $ver -Code $code
        } finally { Pop-Location }
    }

    "release" {
        $ver = $Rest[0]
        if (-not $ver) { throw "用法：ql.ps1 release <版本号> '更新说明'" }
        $notes = if ($Rest.Count -gt 1) { ($Rest[1..($Rest.Count - 1)] -join " ") } else { "v$ver" }

        $log = Join-Path $Root "更新日志.md"
        $has = Select-String -Path $log -Pattern "^### v$([regex]::Escape($ver))" -Quiet
        if (-not $has) {
            throw "更新日志.md 里没有 '### v$ver' 段。先写日志，release.ps1 也会拒。"
        }

        Push-Location $Root
        try {
            & pwsh -NoProfile -ExecutionPolicy Bypass -File ".\release.ps1" -Ver $ver -Notes $notes
        } finally { Pop-Location }
    }

    "status" {
        $verFile = Join-Path $Root "dist\version.txt"
        $dist = if (Test-Path $verFile) { (Get-Content $verFile).Trim() } else { "（还没有 dist/version.txt）" }
        $apks = Get-ChildItem $App -Filter "QuietLedger-v*.apk" | Sort-Object LastWriteTime -Descending | Select-Object -First 3
        Write-Host "dist 里标记的线上版本：$dist" -ForegroundColor Cyan
        Write-Host "本地最近的包："
        $apks | ForEach-Object { "  {0}  {1:N0} 字节  {2}" -f $_.Name, $_.Length, $_.LastWriteTime }

        Push-Location $Root
        try {
            Write-Host "`ngit 状态：" -ForegroundColor Cyan
            & $Git status --short --branch
            Write-Host "`n最近一次提交：" -ForegroundColor Cyan
            & $Git log -1 --oneline
        } finally { Pop-Location }

        Write-Host "`n线上最新 release：" -ForegroundColor Cyan
        try { & $Gh api repos/Zoryo-HY/quiet-ledger/releases/latest --jq '.tag_name + "  " + .published_at' } catch { "  （查不到，可能没网）" }

        Write-Host "`n手机：" -ForegroundColor Cyan
        $dev = & $Adb devices | Select-String "device$"
        if ($dev) { Write-Host "  已连接" -ForegroundColor Green } else { Write-Host "  没有设备（adb devices 为空）" -ForegroundColor Yellow }
    }

    "shot" {
        $dir = Join-Path $Tools "_shot"
        if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir | Out-Null }
        $name = if ($Rest[0]) { $Rest[0] } else { "shot-" + (Get-Date -Format "MMdd-HHmmss") }
        if (-not $name.EndsWith(".png")) { $name += ".png" }
        $path = Join-Path $dir $name

        Add-Type -AssemblyName System.Windows.Forms, System.Drawing
        $vs = [System.Windows.Forms.SystemInformation]::VirtualScreen
        $bmp = New-Object System.Drawing.Bitmap $vs.Width, $vs.Height
        $g = [System.Drawing.Graphics]::FromImage($bmp)
        $g.CopyFromScreen($vs.Left, $vs.Top, 0, 0, $bmp.Size)
        $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
        $g.Dispose(); $bmp.Dispose()
        Write-Host "已保存：$path ($([math]::Round((Get-Item $path).Length / 1KB)) KB)" -ForegroundColor Green
        Write-Output $path
    }

    "adb" {
        if (-not $Rest -or $Rest.Count -eq 0) { & $Adb devices -l; return }
        & $Adb @Rest
    }

    "phone" {
        $dev = & $Adb devices | Select-String "device$"
        if (-not $dev) {
            Write-Host "没有设备。先开 USB 调试或无线调试（见 quiet-ledger skill 第八节）。" -ForegroundColor Yellow
            return
        }
        Write-Host "型号：" -NoNewline; & $Adb shell getprop ro.product.model
        Write-Host "系统：" -NoNewline; & $Adb shell getprop ro.build.version.release
        Write-Host "分辨率/密度：" -NoNewline; & $Adb shell wm size; & $Adb shell wm density
        Write-Host "前台 Activity：" -ForegroundColor Cyan
        & $Adb shell "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity'" 2>$null
        Write-Host "已装的记账 App：" -ForegroundColor Cyan
        & $Adb shell "dumpsys package com.zoryo.quietledger | grep -E 'versionName|versionCode'" 2>$null
    }

    default {
        Write-Host @"
无感记账 · 常用命令

  ql.ps1 test                      跑两套桌面自测
  ql.ps1 build 1.8.3               编译
  ql.ps1 release 1.8.3 "说明"      发版
  ql.ps1 status                    版本 / git / 线上 release / 手机
  ql.ps1 shot [名字]               截桌面到 app\tools\_shot\
  ql.ps1 adb <参数...>             透传 adb
  ql.ps1 phone                     手机信息 + 前台 Activity + App 版本
"@ -ForegroundColor Gray
    }
}