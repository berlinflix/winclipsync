$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationCore,WindowsBase
if ([Threading.Thread]::CurrentThread.ApartmentState -ne 'STA') { throw 'Build icons from PowerShell with -STA.' }
$output = Join-Path $PSScriptRoot '.build'
New-Item -ItemType Directory -Force -Path $output | Out-Null
[xml]$source = Get-Content -LiteralPath "$PSScriptRoot\android\res\drawable\icon.xml" -Raw
$android = 'http://schemas.android.com/apk/res/android'
$width = [double]$source.vector.GetAttribute('viewportWidth', $android)
$height = [double]$source.vector.GetAttribute('viewportHeight', $android)
if ($width -le 0 -or $height -le 0 -or $source.vector.path.Count -eq 0) { throw 'Invalid icon vector' }
$images = [Collections.Generic.List[object]]::new()
foreach ($size in @(16,20,24,32,40,48,64,128,256,512)) {
    $visual = [Windows.Media.DrawingVisual]::new()
    $drawing = $visual.RenderOpen()
    try {
        $drawing.PushTransform([Windows.Media.ScaleTransform]::new($size / $width, $size / $height))
        foreach ($path in $source.vector.path) {
            $brush = [Windows.Media.BrushConverter]::new().ConvertFromString($path.GetAttribute('fillColor', $android))
            $geometry = [Windows.Media.Geometry]::Parse($path.GetAttribute('pathData', $android))
            $drawing.DrawGeometry($brush, $null, $geometry)
        }
        $drawing.Pop()
    } finally { $drawing.Close() }
    $bitmap = [Windows.Media.Imaging.RenderTargetBitmap]::new($size, $size, 96, 96, [Windows.Media.PixelFormats]::Pbgra32)
    $bitmap.Render($visual)
    $encoder = [Windows.Media.Imaging.PngBitmapEncoder]::new()
    $encoder.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($bitmap))
    $memory = [IO.MemoryStream]::new()
    try { $encoder.Save($memory); $bytes = $memory.ToArray() } finally { $memory.Dispose() }
    if ($size -eq 512) { [IO.File]::WriteAllBytes("$output\logo.png", $bytes) }
    else { $images.Add(@{ Size = $size; Bytes = $bytes }); [IO.File]::WriteAllBytes("$output\logo-$size.png", $bytes) }
}
$file = [IO.File]::Create("$output\WinClipSync.ico")
$writer = [IO.BinaryWriter]::new($file)
try {
    $writer.Write([uint16]0); $writer.Write([uint16]1); $writer.Write([uint16]$images.Count)
    $offset = 6 + 16 * $images.Count
    foreach ($image in $images) {
        $dimension = if ($image.Size -eq 256) { 0 } else { $image.Size }
        $writer.Write([byte]$dimension); $writer.Write([byte]$dimension); $writer.Write([byte]0); $writer.Write([byte]0)
        $writer.Write([uint16]1); $writer.Write([uint16]32); $writer.Write([uint32]$image.Bytes.Length); $writer.Write([uint32]$offset)
        $offset += $image.Bytes.Length
    }
    foreach ($image in $images) { $writer.Write([byte[]]$image.Bytes) }
} finally { $writer.Dispose() }
$stream = [IO.File]::OpenRead("$output\WinClipSync.ico")
try {
    $decoded = [Windows.Media.Imaging.IconBitmapDecoder]::new($stream, [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat, [Windows.Media.Imaging.BitmapCacheOption]::OnLoad)
    if ($decoded.Frames.Count -ne $images.Count) { throw 'Missing icon size' }
    for ($index = 0; $index -lt $images.Count; $index++) {
        if ($decoded.Frames[$index].PixelWidth -ne $images[$index].Size -or $decoded.Frames[$index].PixelHeight -ne $images[$index].Size) { throw 'Icon size could not be decoded' }
    }
} finally { $stream.Dispose() }
