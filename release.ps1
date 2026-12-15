param(
    [Parameter(Mandatory = $true)][string]$Ver,
    [string]$Notes = "",
    [int]$Code = 0
)

# QuietLedger one-step release (ASCII only).
# Usage:  pwsh -NoProfile -ExecutionPolicy Bypass -File .\release.ps1 -Ver 1.1 -Notes "fix: xxx"

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$app = Join-Path $root "app"
$gh = "C:\Program Files\GitHub CLI\gh.exe"
$git = "C:\Program Files\Git\cmd\git.exe"
$repo = "Zoryo-HY/quiet-ledger"

if ($Ver -notmatch '^\d+\.\d+(\.\d+)?$') { throw "version must look like 1.1 or 1.1.2" }
if (-not (Test-Path $gh)) { throw "gh not found: $gh" }
if (-not (Test-Path $git)) { throw "git not found: $git" }
if ($Notes -eq "") { $Notes = "QuietLedger v$Ver" }

# 更新日志必须已经写好本版段落，否则不发版。文件名含中文，所以按内容找，不写死路径。
$md = Get-ChildItem -LiteralPath $root -Filter "*.md" -File
$entry = $md | Where-Object {
    (Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8) -match ("### v" + [regex]::Escape($Ver))
}
if (-not $entry) {
    throw "changelog entry '### v$Ver' is missing. Add it before releasing."
}
Write-Host ("changelog: " + ($entry.Name -join ", "))

Write-Host "[1/5] build v$Ver"
# -Code 用来在「版本名没变、但线上已经有更大的 versionCode」时手动抬高
$buildArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", (Join-Path $app "build.ps1"), "-Ver", $Ver)
if ($Code -gt 0) { $buildArgs += @("-Code", "$Code") }
& pwsh @buildArgs
if ($LASTEXITCODE -ne 0) { throw "build failed" }

$built = Join-Path $app "QuietLedger-v$Ver.apk"
if (-not (Test-Path $built)) { throw "apk missing: $built" }
$asset = Join-Path $app "build\quietledger-v$Ver.apk"
Copy-Item -LiteralPath $built -Destination $asset -Force

# 同时放一份进仓库的 dist/，让 jsDelivr 能取到。
# GitHub 的 release 下载域名（objects.githubusercontent.com）在国内经常连不上，
# App 内更新会卡在下载。jsDelivr 走国内 CDN，是那条路不通时的备用通道。
$dist = Join-Path $root "dist"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
Copy-Item -LiteralPath $built -Destination (Join-Path $dist "quietledger.apk") -Force
$verFile = Join-Path $dist "version.txt"
Set-Content -LiteralPath $verFile -Value $Ver -Encoding utf8 -NoNewline
Write-Host "    dist/quietledger.apk staged"

Write-Host "[2/5] commit"
Set-Location -LiteralPath $root
& $git add -A
& $git commit -m "release v$Ver"
if ($LASTEXITCODE -ne 0) { Write-Host "    nothing to commit, continue" }

Write-Host "[3/5] push main"
& $git push origin main
if ($LASTEXITCODE -ne 0) { throw "push failed" }

Write-Host "[4/5] tag v$Ver"
# 允许重跑：上一次如果倒在发布那步，tag 已经推上去了，这里不能直接炸
$existing = & $git tag --list "v$Ver"
if ($existing) {
    Write-Host "    tag already exists, skip"
} else {
    & $git tag "v$Ver"
    & $git push origin "v$Ver"
    if ($LASTEXITCODE -ne 0) { throw "tag push failed" }
}

Write-Host "[5/5] publish release"
# 分两步：先建 release（不带附件），再单独传附件。
# 一步到位时 gh 会自己拼上传请求，重试一次就会撞上 "ReleaseAsset.name already exists"，
# 而且报错时 release 已经被回滚，看不出到底哪步坏了。
# 注意：gh api 404 时会把 {"message":"Not Found"} 打到 stdout，只看返回值是否为空会误判成「已存在」，
# 必须看退出码。
$relId = ""
$probe = & $gh api "repos/$repo/releases/tags/v$Ver" --jq ".id" 2>$null
if ($LASTEXITCODE -eq 0) { $relId = $probe }
if (-not $relId) {
    & $gh api "repos/$repo/releases" -X POST -f "tag_name=v$Ver" -f "name=QuietLedger v$Ver" -f "body=$Notes" --jq ".id"
    if ($LASTEXITCODE -ne 0) { throw "create release failed" }
} else {
    Write-Host "    release already exists, upload only"
}
& $gh release upload "v$Ver" $asset --clobber -R $repo
if ($LASTEXITCODE -ne 0) { throw "upload asset failed" }

Write-Host ""
Write-Host "DONE. Phones running an older build will now see v$Ver in the app."