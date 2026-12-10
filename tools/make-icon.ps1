# Generates the app icon files from code (no external tools). Run: powershell -File tools\make-icon.ps1
# Output (committed, so a normal build never needs this script):
#   app\src\main\resources\icons\app.ico   16, 32, 48, 256 px, PNG-compressed entries
#   extension\icons\icon-16.png, icon-48.png, icon-128.png
Add-Type -AssemblyName System.Drawing
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function New-IconPng([int]$S) {
    $bmp = New-Object System.Drawing.Bitmap $S, $S, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $g.Clear([System.Drawing.Color]::Transparent)
    $m = $S * 0.04; $w = $S - 2 * $m; $r = $S * 0.22
    $p = New-Object System.Drawing.Drawing2D.GraphicsPath
    $p.AddArc($m, $m, $r, $r, 180, 90); $p.AddArc($m + $w - $r, $m, $r, $r, 270, 90)
    $p.AddArc($m + $w - $r, $m + $w - $r, $r, $r, 0, 90); $p.AddArc($m, $m + $w - $r, $r, $r, 90, 90); $p.CloseFigure()
    $top = [System.Drawing.Color]::FromArgb(255, 52, 152, 255)
    $bottom = [System.Drawing.Color]::FromArgb(255, 20, 90, 220)
    $br = New-Object System.Drawing.Drawing2D.LinearGradientBrush ([System.Drawing.PointF]::new(0, 0)), ([System.Drawing.PointF]::new(0, $S)), $top, $bottom
    $g.FillPath($br, $p)
    $white = [System.Drawing.Brushes]::White
    $cx = $S / 2
    $sw = $S * 0.17
    $g.FillRectangle($white, $cx - $sw / 2, $S * 0.18, $sw, $S * 0.32)
    $head = @([System.Drawing.PointF]::new($cx - $S * 0.25, $S * 0.46), [System.Drawing.PointF]::new($cx + $S * 0.25, $S * 0.46), [System.Drawing.PointF]::new($cx, $S * 0.70))
    $g.FillPolygon($white, $head)
    $th = [Math]::Max(1, $S * 0.07)
    $g.FillRectangle($white, $S * 0.24, $S * 0.76, $S * 0.52, $th)
    $g.Dispose()
    $ms = New-Object System.IO.MemoryStream
    $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    return , $ms.ToArray()
}

# extension PNGs
$extDir = Join-Path $root 'extension\icons'
New-Item -ItemType Directory -Force $extDir | Out-Null
foreach ($s in 16, 48, 128) { [System.IO.File]::WriteAllBytes((Join-Path $extDir "icon-$s.png"), (New-IconPng $s)) }

# ICO with PNG entries
$sizes = 16, 32, 48, 256
$pngs = foreach ($s in $sizes) { , (New-IconPng $s) }
$ms = New-Object System.IO.MemoryStream
$bw = New-Object System.IO.BinaryWriter $ms
$bw.Write([uint16]0); $bw.Write([uint16]1); $bw.Write([uint16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $dim = if ($sizes[$i] -ge 256) { 0 } else { $sizes[$i] }
    $bw.Write([byte]$dim); $bw.Write([byte]$dim); $bw.Write([byte]0); $bw.Write([byte]0)
    $bw.Write([uint16]1); $bw.Write([uint16]32)
    $bw.Write([uint32]$pngs[$i].Length); $bw.Write([uint32]$offset)
    $offset += $pngs[$i].Length
}
foreach ($png in $pngs) { $bw.Write($png) }
$bw.Flush()
$resDir = Join-Path $root 'app\src\main\resources\icons'
New-Item -ItemType Directory -Force $resDir | Out-Null
[System.IO.File]::WriteAllBytes((Join-Path $resDir 'app.ico'), $ms.ToArray())
Write-Output "icons written under $root"
