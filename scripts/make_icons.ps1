# 生成各密度的 ic_launcher.png:深色圆角背景 + 白键/黑键图形
Add-Type -AssemblyName System.Drawing

$sizes = @{ 'mdpi' = 48; 'hdpi' = 72; 'xhdpi' = 96; 'xxhdpi' = 144; 'xxxhdpi' = 192 }
$base = Join-Path $PSScriptRoot '..\app\src\main\res'

foreach ($k in 'mdpi','hdpi','xhdpi','xxhdpi','xxxhdpi') {
    $s = $sizes[$k]
    $dir = Join-Path $base ("mipmap-" + $k)
    New-Item -ItemType Directory -Force -Path $dir | Out-Null

    $bmp = New-Object System.Drawing.Bitmap($s, $s)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias

    # 深色背景(圆角)
    $r = [int]($s * 0.18)
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $path.AddArc(0, 0, 2*$r, 2*$r, 180, 90)
    $path.AddArc($s - 2*$r, 0, 2*$r, 2*$r, 270, 90)
    $path.AddArc($s - 2*$r, $s - 2*$r, 2*$r, 2*$r, 0, 90)
    $path.AddArc(0, $s - 2*$r, 2*$r, 2*$r, 90, 90)
    $path.CloseFigure()
    $bg = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255,16,19,24))
    $g.FillPath($bg, $path)

    # 白键(5 条)
    $white = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255,243,241,236))
    $kw = [int]($s / 5)
    $ky = [int]($s * 0.25)
    for ($i = 0; $i -lt 5; $i++) {
        $g.FillRectangle($white, ($i*$kw + 1), $ky, ($kw - 2), ($s - $ky - 2))
    }

    # 黑键(3 条)
    $black = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255,23,25,31))
    $bw = [int]($kw * 0.6)
    $bh = [int]($s * 0.4)
    foreach ($i in @(1, 2, 4)) {
        $g.FillRectangle($black, ($i*$kw - [int]($bw/2)), $ky, $bw, $bh)
    }

    $g.Dispose()
    $bmp.Save((Join-Path $dir 'ic_launcher.png'), [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    Write-Host "ic_launcher.png -> $dir ($s px)"
}
Write-Host "icons done"
