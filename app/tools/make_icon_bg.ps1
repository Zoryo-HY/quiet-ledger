Add-Type -AssemblyName System.Drawing

# 把用户给的图标原图裁成满版黑方，供自适应图标当背景层用。
# 原图自带圆角和白边，直接用会被系统二次裁切；裁掉白边后由系统自己裁形状，才是对的。

$src = 'C:\Users\24644\AppData\Local\Doubao\User Data\ClipboardTemp\4742bd74-9859-4de5-8f24-1a0b5183fb43.png'
$dst = 'C:\Users\24644\Doubao\chats\2026-12-14\new-chat\app\res\drawable-nodpi\ic_bg.png'

$img = [System.Drawing.Bitmap]::FromFile($src)

$minX = $img.Width; $minY = $img.Height; $maxX = -1; $maxY = -1
for ($y = 0; $y -lt $img.Height; $y++) {
    for ($x = 0; $x -lt $img.Width; $x++) {
        $c = $img.GetPixel($x, $y)
        if ($c.A -gt 8 -and ($c.R -lt 235 -or $c.G -lt 235 -or $c.B -lt 235)) {
            if ($x -lt $minX) { $minX = $x }
            if ($x -gt $maxX) { $maxX = $x }
            if ($y -lt $minY) { $minY = $y }
            if ($y -gt $maxY) { $maxY = $y }
        }
    }
}
Write-Output "content box: $minX,$minY -> $maxX,$maxY  (image $($img.Width)x$($img.Height))"

# 往里收 2px，避开边缘的抗锯齿白边
$pad = 6
$rect = New-Object System.Drawing.Rectangle ($minX + $pad), ($minY + $pad), ($maxX - $minX - $pad * 2 + 1), ($maxY - $minY - $pad * 2 + 1)

$size = 432
$out = New-Object System.Drawing.Bitmap $size, $size
$g = [System.Drawing.Graphics]::FromImage($out)
$g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality

# 先铺满墨底，再画裁剪后的原图，避免边缘出现透明细线
$bg = New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#16181A'))
$g.FillRectangle($bg, 0, 0, $size, $size)

# 原图自带圆角，放大到满版后四角是白纸色。用圆角裁剪把这些角切掉，露出墨底
$clip = New-Object System.Drawing.Drawing2D.GraphicsPath
$r = [float]($size * 0.22)
$d = $r * 2
$clip.AddArc(0, 0, $d, $d, 180, 90)
$clip.AddArc($size - $d, 0, $d, $d, 270, 90)
$clip.AddArc($size - $d, $size - $d, $d, $d, 0, 90)
$clip.AddArc(0, $size - $d, $d, $d, 90, 90)
$clip.CloseFigure()
$g.SetClip($clip)

$dest = New-Object System.Drawing.Rectangle 0, 0, $size, $size
$g.DrawImage($img, $dest, $rect, [System.Drawing.GraphicsUnit]::Pixel)

New-Item -ItemType Directory -Force -Path (Split-Path $dst) | Out-Null
$out.Save($dst, [System.Drawing.Imaging.ImageFormat]::Png)

$g.Dispose(); $out.Dispose(); $img.Dispose()
Write-Output "saved -> $dst"