Add-Type -AssemblyName System.Drawing

# 把三个候选按安卓启动器的真实裁切画出来，重点是看 48px 还认不认得出

$bg     = [System.Drawing.ColorTranslator]::FromHtml('#16181A')
$gold   = [System.Drawing.ColorTranslator]::FromHtml('#C9A227')
$paper  = [System.Drawing.ColorTranslator]::FromHtml('#FAF9F7')
$light  = [System.Drawing.ColorTranslator]::FromHtml('#F2F1EE')
$dark   = [System.Drawing.ColorTranslator]::FromHtml('#0B0C0E')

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

function Draw-Variant($g, [string]$name, [float]$size, [float]$cx, [float]$cy) {
    $k = $size / 108.0
    $mask = New-RoundPath ($cx - $size / 2) ($cy - $size / 2) $size $size ($size * 0.215)
    $old = $g.Save()
    $g.SetClip($mask)

    $g.TranslateTransform($cx, $cy)
    $g.ScaleTransform($k, $k)
    $g.TranslateTransform(-54, -54)

    $bgBrush    = New-Object System.Drawing.SolidBrush $bg
    $goldBrush  = New-Object System.Drawing.SolidBrush $gold
    $paperBrush = New-Object System.Drawing.SolidBrush $paper
    $g.FillRectangle($bgBrush, 0, 0, 108, 108)

    if ($name -eq 'A') {
        # 两条横线 + 一个赭点
        $b1 = New-RoundPath 28 33 30 12 6
        $b2 = New-RoundPath 28 57 52 12 6
        $g.FillPath($paperBrush, $b1)
        $g.FillPath($paperBrush, $b2)
        $g.FillEllipse($goldBrush, 63, 30, 18, 18)
        $b1.Dispose(); $b2.Dispose()
    }
    elseif ($name -eq 'B') {
        # 两页：暖纸前页 + 赭金后页
        $g.RotateTransform(-5)
        $back  = New-RoundPath 42 30 42 48 12
        $front = New-RoundPath 30 34 34 46 11
        $g.FillPath($goldBrush, $back)
        $g.FillPath($paperBrush, $front)
        $back.Dispose(); $front.Dispose()
    }
    else {
        # 缺口方框 + 赭点
        $pen = New-Object System.Drawing.Pen $paper, 7
        $pen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
        $pen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
        $box = New-RoundPath 33 34 41 41 12
        $g.DrawPath($pen, $box)
        # 用底色把右上角抹掉，留出缺口
        $g.FillRectangle($bgBrush, 56, 24, 26, 22)
        $g.FillEllipse($goldBrush, 63, 31, 18, 18)
        $box.Dispose(); $pen.Dispose()
    }

    $g.Restore($old)
    $bgBrush.Dispose(); $goldBrush.Dispose(); $paperBrush.Dispose(); $mask.Dispose()
}

$W = 1320; $H = 700
$bmp = New-Object System.Drawing.Bitmap $W, $H
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.Clear($light)
$lb = New-Object System.Drawing.SolidBrush $light
$db = New-Object System.Drawing.SolidBrush $dark
$g.FillRectangle($lb, 0, 0, $W, 340)
$g.FillRectangle($db, 0, 340, $W, $H - 340)

$cols = @(230, 660, 1090)
$names = @('A', 'B', 'C')

for ($i = 0; $i -lt 3; $i++) {
    $x = $cols[$i]
    Draw-Variant $g $names[$i] 160 ($x - 55) 170
    Draw-Variant $g $names[$i] 48  ($x + 70) 190
    Draw-Variant $g $names[$i] 160 ($x - 55) 520
    Draw-Variant $g $names[$i] 48  ($x + 70) 540
}

$out = 'C:\Users\24644\Doubao\chats\2026-12-14\new-chat\图标三选一.png'
$bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()

# 再看一眼最终选定的那个，全尺寸
$bmp2 = New-Object System.Drawing.Bitmap 1300, 620
$g2 = [System.Drawing.Graphics]::FromImage($bmp2)
$g2.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g2.Clear($light)
$lb2 = New-Object System.Drawing.SolidBrush $light
$db2 = New-Object System.Drawing.SolidBrush $dark
$g2.FillRectangle($lb2, 0, 0, 1300, 300)
$g2.FillRectangle($db2, 0, 300, 1300, 320)
$sizes = @(192, 96, 64, 48)
$x = 150
foreach ($sz in $sizes) { Draw-Variant $g2 'B' $sz $x 150; $x += $sz + 90 }
$x = 150
foreach ($sz in $sizes) { Draw-Variant $g2 'B' $sz $x 460; $x += $sz + 90 }
$out2 = 'C:\Users\24644\Doubao\chats\2026-12-14\new-chat\图标预览.png'
$bmp2.Save($out2, [System.Drawing.Imaging.ImageFormat]::Png)
$g2.Dispose(); $bmp2.Dispose()

Write-Output "saved -> $out"
Write-Output "saved -> $out2"