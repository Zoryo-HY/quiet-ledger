# 数据库迁移自测（第三套测试，和通知、账单分开跑）
#
# 为什么单独一套：那两套验的是「文本读得对不对」，一行 SQL 都没碰过。
# 而这个 App 已经把 txn 表从第 1 版改到第 10 版，真正会丢数据的是 onUpgrade。
#
# 它不手抄 SQL：直接从 Ledger.java 里读出建表语句和 ALTER 语句，在内存 SQLite 里真跑一遍。
# 改了 DB_VER 却没加 ALTER，或者加了 ALTER 却没更新 onCreate，这里立刻会红。

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$py = "C:\Users\24644\AppData\Local\Python\bin\python.exe"
if (-not (Test-Path $py)) {
    $py = (Get-Command python -ErrorAction SilentlyContinue).Source
}
if (-not $py) {
    Write-Host "找不到 python，跳过迁移测试"
    exit 1
}

& $py (Join-Path $PSScriptRoot "migrate_test.py")
exit $LASTEXITCODE