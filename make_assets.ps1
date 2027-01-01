# Generates launcher icon and TV banner for the MuMuLink Receiver app.
# Pure ASCII script (PS 5.1 safe). Chinese text is built from unicode code points.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$proj = Join-Path $root 'MuMuReceiver'
# Standalone repo keeps the source icon next to this script; fall back to the MuMuLink layout.
$iconSrc = Join-Path $root 'icon-256.png'
if (-not (Test-Path $iconSrc)) {
    $repo = Split-Path -Parent (Split-Path -Parent $root)
    $iconSrc = Join-Path $repo 'assets\icon-256.png'
}

# ---- 1. launcher icon 192x192 (xxxhdpi) ----
$iconDir = Join-Path $proj 'res\mipmap-xxxhdpi'
New-Item -ItemType Directory -Force -Path $iconDir | Out-Null
$srcBmp = [System.Drawing.Image]::FromFile($iconSrc)
$iconBmp = New-Object System.Drawing.Bitmap 192, 192
$g = [System.Drawing.Graphics]::FromImage($iconBmp)
$g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
$g.Clear([System.Drawing.Color]::Transparent)
$g.DrawImage($srcBmp, 0, 0, 192, 192)
$iconBmp.Save((Join-Path $iconDir 'ic_launcher.png'), [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $iconBmp.Dispose(); $srcBmp.Dispose()

# ---- 2. TV banner 320x180 ----
$drawDir = Join-Path $proj 'res\drawable'
New-Item -ItemType Directory -Force -Path $drawDir | Out-Null
$W = 320; $H = 180
$bmp = New-Object System.Drawing.Bitmap $W, $H
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::AntiAliasGridFit
$rect = New-Object System.Drawing.Rectangle 0, 0, $W, $H
$c1 = [System.Drawing.Color]::FromArgb(255, 14, 17, 22)
$c2 = [System.Drawing.Color]::FromArgb(255, 26, 40, 58)
$brushBg = New-Object System.Drawing.Drawing2D.LinearGradientBrush $rect, $c1, $c2, 35.0
$g.FillRectangle($brushBg, $rect)

# accent glow block on the left
$accent = [System.Drawing.Color]::FromArgb(255, 77, 163, 255)
$soft = [System.Drawing.Color]::FromArgb(70, 77, 163, 255)
$brushSoft = New-Object System.Drawing.SolidBrush $soft
$g.FillEllipse($brushSoft, -70, 30, 240, 240)
$brushAccent = New-Object System.Drawing.SolidBrush $accent

# little phone/screen glyph
$g.FillRectangle($brushAccent, 26, 62, 52, 34)
$brushDark = New-Object System.Drawing.SolidBrush $c1
$g.FillRectangle($brushDark, 30, 66, 44, 26)
$g.FillRectangle($brushAccent, 46, 100, 12, 6)
$g.FillRectangle($brushAccent, 38, 108, 28, 4)

# texts: "MuMuLink" + receiver (Chinese built from code points -> ASCII safe file)
$cnReceiver = [string]::new([char[]]@(0x63A5, 0x6536, 0x7AEF))
$white = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 230, 234, 240))
$dim = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 154, 164, 178))
$fTitle = New-Object System.Drawing.Font 'Segoe UI', 30, ([System.Drawing.FontStyle]::Bold), ([System.Drawing.GraphicsUnit]::Pixel)
$fSub = New-Object System.Drawing.Font 'Microsoft YaHei', 17, ([System.Drawing.FontStyle]::Regular), ([System.Drawing.GraphicsUnit]::Pixel)
$g.DrawString('MuMuLink', $fTitle, $white, 92, 54)
$g.DrawString($cnReceiver + '  Cast Receiver', $fSub, $dim, 96, 100)

$bmp.Save((Join-Path $drawDir 'banner.png'), [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()

# ---- 3. in-app logo 256x256 (drawable/logo.png), used by header + About card ----
$srcBmp2 = [System.Drawing.Image]::FromFile($iconSrc)
$logoBmp = New-Object System.Drawing.Bitmap 256, 256
$g2 = [System.Drawing.Graphics]::FromImage($logoBmp)
$g2.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g2.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
$g2.Clear([System.Drawing.Color]::Transparent)
$g2.DrawImage($srcBmp2, 0, 0, 256, 256)
$logoBmp.Save((Join-Path $drawDir 'logo.png'), [System.Drawing.Imaging.ImageFormat]::Png)
$g2.Dispose(); $logoBmp.Dispose(); $srcBmp2.Dispose()

Write-Host 'assets ok: ic_launcher.png (192x192), banner.png (320x180), logo.png (256x256)'
