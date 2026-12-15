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

Write-Host "[2/5] commit"
Set-Location -LiteralPath $root
& $git add -A
& $git commit -m "release v$Ver"
if ($LASTEXITCODE -ne 0) { Write-Host "    nothing to commit, continue" }

Write-Host "[3/5] push main"
& $git push origin main
if ($LASTEXITCODE -ne 0) { throw "push failed" }

Write-Host "[4/5] tag v$Ver"
& $git tag "v$Ver"
& $git push origin "v$Ver"
if ($LASTEXITCODE -ne 0) { throw "tag push failed" }

Write-Host "[5/5] publish release"
& $gh release create "v$Ver" $asset -R $repo --title "QuietLedger v$Ver" --notes $Notes
if ($LASTEXITCODE -ne 0) { throw "release failed" }

Write-Host ""
Write-Host "DONE. Phones running an older build will now see v$Ver in the app."