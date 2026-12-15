param(
    [Parameter(Mandatory = $true)][string]$Ver,
    [Parameter(Mandatory = $true)][int]$Code,
    [string]$Notes = ""
)

# QuietLedger silent re-upload (ASCII only).
# Replace the asset of an EXISTING release without cutting a new version number.
# versionName stays the same, versionCode goes up, so phones already on this
# version still see an update in the app.
#
# Usage:  pwsh -NoProfile -ExecutionPolicy Bypass -File .\reupload.ps1 -Ver 1.6 -Code 10601
#         pwsh -NoProfile -ExecutionPolicy Bypass -File .\reupload.ps1 -Ver 1.6 -Code 10602 -Notes "fix: ..."
#
# Rule of thumb: Code 10600 is v1.6 itself; every re-upload adds 1.

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$app = Join-Path $root "app"
$gh = "C:\Program Files\GitHub CLI\gh.exe"
$git = "C:\Program Files\Git\cmd\git.exe"
$repo = "Zoryo-HY/quiet-ledger"

if ($Ver -notmatch '^\d+\.\d+(\.\d+)?$') { throw "Ver must look like 1.6" }
if (-not (Test-Path $gh)) { throw "gh not found: $gh" }
if (-not (Test-Path $git)) { throw "git not found: $git" }

Write-Host "[1/5] check release v$Ver exists"
& $gh release view "v$Ver" -R $repo --json tagName | Out-Null
if ($LASTEXITCODE -ne 0) { throw "release v$Ver not found. Use release.ps1 for a new version." }

Write-Host "[2/5] build v$Ver (versionCode $Code)"
& pwsh -NoProfile -ExecutionPolicy Bypass -File (Join-Path $app "build.ps1") -Ver $Ver -Code $Code
if ($LASTEXITCODE -ne 0) { throw "build failed" }

$built = Join-Path $app "QuietLedger-v$Ver.apk"
if (-not (Test-Path $built)) { throw "apk missing: $built" }

Write-Host "[3/5] commit"
Set-Location -LiteralPath $root
& $git add -A
& $git commit -m "rebuild v$Ver (code $Code)"
if ($LASTEXITCODE -ne 0) { Write-Host "    nothing to commit, continue" }

Write-Host "[4/5] push main"
& $git push origin main
if ($LASTEXITCODE -ne 0) { throw "push failed" }

Write-Host "[5/5] replace asset on release v$Ver"
# asset 名要和已有的一致才谈得上覆盖，而 gh 的 file#label 只改 label 不改 name，
# 所以先复制成小写名（和 release.ps1 上传时用的名字对齐）。
$asset = Join-Path $app ("build\quietledger-v$Ver.apk")
Copy-Item -LiteralPath $built -Destination $asset -Force
& $gh release upload "v$Ver" $asset -R $repo --clobber
if ($LASTEXITCODE -ne 0) { throw "upload failed" }

if ($Notes -ne "") {
    & $gh release edit "v$Ver" -R $repo --notes $Notes
    if ($LASTEXITCODE -ne 0) { throw "notes update failed" }
}

Write-Host ""
Write-Host "DONE. release v$Ver now carries versionCode $Code."
Write-Host "Phones on an older code will see the update; phones already on $Code will not."