param([switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$exePath = Join-Path $root 'dist\WinClipSync.exe'
if (!$SkipBuild) {
    if (@(Get-Process WinClipSync -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $exePath }).Count -gt 0) {
        throw 'Exit the WinClipSync tray client before building release files.'
    }
    & "$root\test.ps1"
    if ($LASTEXITCODE -ne 0) { throw 'Release checks failed' }
}

[xml]$manifest = Get-Content -LiteralPath "$root\android\AndroidManifest.xml" -Raw
$version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
if ($version -notmatch '^\d+(\.\d+){1,3}$') { throw 'Unsupported release version' }
$apkPath = Join-Path $root 'dist\WinClipSync.apk'
$apkDigest = (Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash
$assembly = [Reflection.Assembly]::LoadFile($exePath)
$pin = $assembly.GetType('WinClipSync.ApkIdentity').GetField('Sha256', [Reflection.BindingFlags]'NonPublic,Static').GetRawConstantValue()
if ($pin -ne $apkDigest) { throw 'Windows build does not pin the release APK' }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
$signature = & "$sdk\build-tools\36.0.0\apksigner.bat" verify --verbose --print-certs $apkPath
if ($LASTEXITCODE -ne 0) { throw 'Release APK signature rejected' }
$certificate = [regex]::Matches(($signature -join "`n"), '(?m)^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]{64})\s*$')
if ($certificate.Count -ne 1) { throw 'Could not identify the release APK signer' }

$assets = Join-Path $root "dist\releases\$version-preview"
if (Test-Path -LiteralPath $assets) { throw 'Release directory already exists; preserve it or move it aside before rebuilding.' }
New-Item -ItemType Directory -Path $assets | Out-Null
$stage = Join-Path $root ('.build\release-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
$zipEntries = @('WinClipSync.exe', 'WinClipSync.exe.config', 'allow-local-wifi.ps1', 'SETUP.md', 'SECURITY.md', 'LICENSE')
foreach ($name in $zipEntries) {
    $source = if ($name -like 'WinClipSync.exe*') { Join-Path "$root\dist" $name } else { Join-Path $root $name }
    Copy-Item -LiteralPath $source -Destination (Join-Path $stage $name)
}
$zipPath = Join-Path $assets "WinClipSync-$version-preview-windows.zip"
Compress-Archive -LiteralPath @($zipEntries | ForEach-Object { Join-Path $stage $_ }) -DestinationPath $zipPath
$archive = [IO.Compression.ZipFile]::OpenRead($zipPath)
try {
    $actualEntries = @($archive.Entries | ForEach-Object FullName | Sort-Object)
    if ($actualEntries.Count -ne $zipEntries.Count -or @(Compare-Object ($zipEntries | Sort-Object) $actualEntries).Count -ne 0) { throw 'Unexpected file in release ZIP' }
} finally { $archive.Dispose() }
Copy-Item -LiteralPath $apkPath -Destination (Join-Path $assets "WinClipSync-$version-preview.apk")
foreach ($name in @('SETUP.md', 'SECURITY.md', 'RELEASE_NOTES.md', 'LICENSE', 'TESTING.md', 'BATTERY.md')) { Copy-Item -LiteralPath (Join-Path $root $name) -Destination (Join-Path $assets $name) }
$windowsSignature = (Get-AuthenticodeSignature -LiteralPath $exePath).Status
[IO.File]::WriteAllLines((Join-Path $assets 'VERIFY.txt'), @(
    "WinClipSync $version preview",
    'APK signature verified; Windows build pins this exact APK.',
    ('APK signer certificate SHA-256: ' + $certificate[0].Groups[1].Value.ToUpperInvariant()),
    ('Windows Authenticode status: ' + $windowsSignature),
    'SHA256SUMS.txt detects byte changes; obtain it from a trusted release channel.',
    'Preview: see RELEASE_NOTES.md and SECURITY.md for unverified scope and risks.'
))
$hashes = @(Get-ChildItem -LiteralPath $assets -File | Sort-Object Name | ForEach-Object {
    (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() + '  ' + $_.Name
})
[IO.File]::WriteAllLines((Join-Path $assets 'SHA256SUMS.txt'), $hashes)
Get-ChildItem -LiteralPath $assets -File | Select-Object Name, Length
