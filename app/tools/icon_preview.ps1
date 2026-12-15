Add-Type -AssemblyName System.Drawing

# 把图标按安卓自适应图标的实际裁切方式画出来，看 48px 下还认不认得出

$bg     = [System.Drawing.ColorTranslator]::FromHtml('#16181A')
$gold   = [System.Drawing.ColorTranslator]::FromHtml('#C9A227')
$paper  = [System.Drawing.ColorTranslator]::FromHtml('#FAF9F7')
$lightBg = [System.Drawing.ColorTranslator]::FromHtml('#F2F1EE')
$darkBg  = [System.Drawing.ColorTranslator]::FromHtml('#0B0C0E')

function New-RoundPath([float]$x, [float]$y, [float]$w, [float]$h, [float]$r) {
    $p = New-Object System.Drawing.Drawing2D.GraphicsPath
    $d = $r * 2
    $p.AddArc($x, $y, $d, $d, 180, 90)
    $p.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
    $p.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
    $p.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
    $p.CloseFigure()
    return $p
}

function Draw-Icon($g, [float]$size, [float]$cx, [float]$cy) {
    $k = $size / 108.0
    # 启动器给的是圆角方 / 圆形遮罩，这里按圆角方 22% 模拟
    $mask = New-RoundPath ($cx - $size / 2) ($cy - $size / 2) $size $size ($size * 0.215)
    $old = $g.Save()
    $g.SetClip($mask)

    $g.TranslateTransform($cx, $cy)
    $g.ScaleTransform($k, $k)
    $g.TranslateTransform(-54, -54)

    $s = New-Object System.Drawing.SolidBrush $bg
    $g.FillRectangle($s, 0, 0, 108, 108)

    $g.RotateTransform(-7)

    $goldBrush = New-Object System.Drawing.SolidBrush $gold
    $paperBrush = New-Object System.Drawing.SolidBrush $paper
    $pBack = New-RoundPath 47 27 30 43 5
    $pFront = New-RoundPath 31 36 30 46 5
    $g.FillPath($goldBrush, $pBack)
    $g.FillPath($paperBrush, $pFront)

    $pen = New-Object System.Drawing.Pen $bg, 3.2
    $pen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
    $pen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
    $g.DrawLine($pen, 38, 51, 54, 51)
    $g.DrawLine($pen, 38, 60, 54, 60)
    $g.DrawLine($pen, 38, 69, 48, 69)

    $g.Restore($old)
    $pen.Dispose(); $goldBrush.Dispose(); $paperBrush.Dispose(); $s.Dispose(); $mask.Dispose()
}

$W = 1300; $H = 620
$bmp = New-Object System.Drawing.Bitmap $W, $H
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g.Clear($lightBg)

$lb = New-Object System.Drawing.SolidBrush $lightBg
$db = New-Object System.Drawing.SolidBrush $darkBg
$g.FillRectangle($lb, 0, 0, $W, 300)
$g.FillRectangle($db, 0, 300, $W, $H - 300)

# 浅色桌面上，依次 192 / 96 / 64 / 48
$sizes = @(192, 96, 64, 48)
$x = 150
foreach ($sz in $sizes) {
    Draw-Icon $g $sz $x 150
    $x += $sz + 90
}

# 深色桌面上，同样的尺寸
$x = 150
foreach ($sz in $sizes) {
    Draw-Icon $g $sz $x 460
    $x += $sz + 90
}

$out = 'C:\Users\24644\Doubao\chats\2026-12-14\new-chat\图标预览.png'
$bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
Write-Output "saved -> $out"