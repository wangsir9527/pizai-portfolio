# Rebuild the four reviewed runtime sprites; never edit or overwrite the masters.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$resourceDirectory = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../app/src/main/res/drawable-nodpi'))
$frames = @(
    @{ Master='left_master.png'; Output='pet_dock_left_open.png'; Side='left'; Hash='51F22DFC0F7A889A545431A6AD5E4884E61A7984629C81EA577C4C812CCFBE10' },
    @{ Master='left_closed_master.png'; Output='pet_dock_left_closed.png'; Side='left'; Hash='553D6AFE50DE2A13C1E70A4E1B0005484DCA972AA2BDD5E0454A6AFE3FC8E605' },
    @{ Master='right_master.png'; Output='pet_dock_right_open.png'; Side='right'; Hash='220189FFAC7CB646754CCA1F3CC401E1DCD3BA0B5BFFF7A5A30810ED73DF811D' },
    @{ Master='right_closed_master.png'; Output='pet_dock_right_closed.png'; Side='right'; Hash='8A299D8C988C9C73A2BD20BF0594A9DC55599703B2A4C983BD6173BA5BE9EF74' }
)
# Fixed transforms, not a per-frame auto-crop: blinking must not shift the cat.
# In a 64dp window with 40dp visible, the physical screen edge is x=192/320 on this canvas.
# Fit the entire nonzero-alpha height (source y=37..1236), including barely visible
# generated pixels, into y=32..480. Do not erase pixels using an opacity threshold.
$placement = @{
    left = @{ Scale=(448.0/1200); SourceTop=37; SourceGrip=245; TargetGrip=192 }
    right = @{ Scale=(448.0/1200); SourceTop=37; SourceGrip=1083; TargetGrip=320 }
}
foreach ($frame in $frames) {
    $sourcePath = Join-Path $PSScriptRoot $frame.Master
    if ((Get-FileHash -LiteralPath $sourcePath -Algorithm SHA256).Hash -ne $frame.Hash) {
        throw "Unreviewed master: $sourcePath"
    }
}
foreach ($frame in $frames) {
    $source = [Drawing.Image]::FromFile((Join-Path $PSScriptRoot $frame.Master))
    $canvas = [Drawing.Bitmap]::new(512, 512, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $graphics = [Drawing.Graphics]::FromImage($canvas)
    try {
        if ($source.Width -ne 1254 -or $source.Height -ne 1254) { throw 'Unexpected master size' }
        $pose = $placement[$frame.Side]
        $scale = $pose.Scale
        $x = $pose.TargetGrip - $pose.SourceGrip * $scale
        $y = 32 - $pose.SourceTop * $scale
        $graphics.Clear([Drawing.Color]::Transparent)
        $graphics.CompositingMode = [Drawing.Drawing2D.CompositingMode]::SourceCopy
        $graphics.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $graphics.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::HighQuality
        $destination = [Drawing.RectangleF]::new($x, $y, $source.Width*$scale, $source.Height*$scale)
        $sourceRectangle = [Drawing.RectangleF]::new(0, 0, $source.Width, $source.Height)
        $graphics.DrawImage($source, $destination, $sourceRectangle, [Drawing.GraphicsUnit]::Pixel)
        $outputPath = Join-Path $resourceDirectory $frame.Output
        $canvas.Save($outputPath, [Drawing.Imaging.ImageFormat]::Png)
        Get-FileHash -LiteralPath $outputPath -Algorithm SHA256 | Select-Object Path, Hash
    } finally {
        $graphics.Dispose()
        $canvas.Dispose()
        $source.Dispose()
    }
}
