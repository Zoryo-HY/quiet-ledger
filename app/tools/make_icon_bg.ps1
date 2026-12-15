Add-Type -AssemblyName System.Drawing

# 把用户给的图标原图做成自适应图标的背景层。
# 原图本身就是黑底满版、主体居中的方图，直接等比缩到 432 最忠实：
# 系统会把 108dp 画布裁成图标形状，可见区只有中间约 66%，
# 主体占 57% 左右，裁完之后视觉上正好撑满，也不会在边缘留下色块。

$src = 'C:\Users\24644\xwechat_files\wxid_405gwn40l9gm22_8a7c\temp\RWTemp\2026-12\a504ff3362c0a9dfb316e02b1df693fb.png'
$dst = 'C:\Users\24644\Doubao\chats\2026-12-14\new-chat\app\res\drawable-nodpi\ic_bg.png'

$img = [System.Drawing.Bitmap]::FromFile($src)
Write-Output "source: $($img.Width)x$($img.Height)"

$size = 432
$out = New-Object System.Drawing.Bitmap $size, $size
$g = [System.Drawing.Graphics]::FromImage($out)
$g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality

$dest = New-Object System.Drawing.Rectangle 0, 0, $size, $size
$g.DrawImage($img, $dest)

New-Item -ItemType Directory -Force -Path (Split-Path $dst) | Out-Null
$out.Save($dst, [System.Drawing.Imaging.ImageFormat]::Png)

$g.Dispose(); $out.Dispose(); $img.Dispose()
Write-Output "saved -> $dst"