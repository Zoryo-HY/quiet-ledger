Add-Type -AssemblyName System.Drawing

# 把用户给的图标原图做成自适应图标的背景层。
#
# 原图是满版黑底（采样四角 #161718 上下浮动 ±3）、主体居中的方图。
# 系统画布 108dp，可见区只有中间约 66.7%，即 432 里的中间 288。
# 之前直接把整图缩到 432 铺满，主体占了可见区的 85%，真机上顶到边框，没有留白。
# 现在缩到 $inner 居中，四周用同一种墨色填（和原图边缘同色，接缝看不见），
# 主体落到可见区 69% 左右，四周留白。
#
# 要再大一点就把 $inner 往上调，要更多留白就往下调（单位：432 画布内的像素）。

$src = 'C:\Users\24644\xwechat_files\wxid_405gwn40l9gm22_8a7c\temp\RWTemp\2026-12\a504ff3362c0a9dfb316e02b1df693fb.png'
$dst = 'C:\Users\24644\Doubao\chats\2026-12-14\new-chat\app\res\drawable-nodpi\ic_bg.png'

$size = 432
$inner = 352
$ink = [System.Drawing.Color]::FromArgb(255, 22, 23, 24)

$img = [System.Drawing.Bitmap]::FromFile($src)
Write-Output "source: $($img.Width)x$($img.Height)"

$out = New-Object System.Drawing.Bitmap $size, $size
$g = [System.Drawing.Graphics]::FromImage($out)
$g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
$g.Clear($ink)

$pad = [int](($size - $inner) / 2)
$dest = New-Object System.Drawing.Rectangle $pad, $pad, $inner, $inner
$g.DrawImage($img, $dest)

New-Item -ItemType Directory -Force -Path (Split-Path $dst) | Out-Null
$out.Save($dst, [System.Drawing.Imaging.ImageFormat]::Png)

Write-Output "subject in visible area: $([math]::Round(875.0 * $inner / 1536 / 288 * 100, 1))%"
Write-Output "saved -> $dst"

$g.Dispose(); $out.Dispose(); $img.Dispose()