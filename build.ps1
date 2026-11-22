param([switch]$Tests)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Program Files\Android\Android Studio\jbr' }
$tools = Join-Path $sdk 'build-tools\36.0.0'
$androidJar = Join-Path $sdk 'platforms\android-36\android.jar'
$stage = Join-Path $root '.build'
$dist = Join-Path $root 'dist'
$env:JAVA_HOME = $javaHome
if (Test-Path "$stage\signing.pass") {
    $protected = [Security.Cryptography.ProtectedData]::Protect([IO.File]::ReadAllBytes("$stage\signing.pass"), $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
    [IO.File]::WriteAllBytes("$stage\signing.secret", $protected)
    Remove-Item -LiteralPath "$stage\signing.pass"
}
if (Test-Path "$stage\signing.secret") {
    $password = [Text.Encoding]::UTF8.GetString([Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes("$stage\signing.secret"), $null, [Security.Cryptography.DataProtectionScope]::CurrentUser))
} else {
    $password = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
}
$env:UNI_SIGNING_PASSWORD = $password
try {
foreach ($name in @('classes', 'generated', 'dex', 'fixture-classes', 'fixture-dex', 'fixture-assets')) {
    $generatedPath = [IO.Path]::GetFullPath((Join-Path $stage $name))
    if (!$generatedPath.StartsWith($stage + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Generated path escapes build directory' }
    if (Test-Path -LiteralPath $generatedPath) { Remove-Item -LiteralPath $generatedPath -Recurse -Force }
}
foreach ($directory in @($stage, $dist, "$stage\classes", "$stage\generated", "$stage\dex", "$stage\tests")) {
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
}
function Invoke-Checked([string]$File, [string[]]$Arguments) {
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Build tool failed: $File" }
}
& "$root\build-icon.ps1"
Invoke-Checked "$tools\aapt2.exe" @('compile', '--dir', "$root\android\res", '-o', "$stage\resources.zip")
Invoke-Checked "$tools\aapt2.exe" @('link', '-o', "$stage\unsigned.apk", '--manifest', "$root\android\AndroidManifest.xml", '-I', $androidJar, '--java', "$stage\generated", "$stage\resources.zip")
$sources = @(Get-ChildItem "$root\android\src", "$stage\generated" -Recurse -Filter '*.java' | ForEach-Object FullName)
Invoke-Checked "$javaHome\bin\javac.exe" (@('--release', '8', '-encoding', 'UTF-8', '-cp', $androidJar, '-d', "$stage\classes") + $sources)
Invoke-Checked "$javaHome\bin\jar.exe" @('--create', '--file', "$stage\classes.jar", '-C', "$stage\classes", '.')
Invoke-Checked "$javaHome\bin\java.exe" @('-cp', "$tools\lib\d8.jar", 'com.android.tools.r8.D8', '--release', '--min-api', '34', '--lib', $androidJar, '--output', "$stage\dex", "$stage\classes.jar")
Invoke-Checked "$javaHome\bin\jar.exe" @('--update', '--file', "$stage\unsigned.apk", '--date=2000-01-01T00:00:00Z', '--no-manifest', '-C', "$stage\dex", 'classes.dex')
Invoke-Checked "$tools\zipalign.exe" @('-f', '4', "$stage\unsigned.apk", "$stage\aligned.apk")
if (!(Test-Path "$stage\signing.p12")) {
    $protected = [Security.Cryptography.ProtectedData]::Protect([Text.Encoding]::UTF8.GetBytes($password), $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
    [IO.File]::WriteAllBytes("$stage\signing.secret", $protected)
    Invoke-Checked "$javaHome\bin\keytool.exe" @('-genkeypair', '-keystore', "$stage\signing.p12", '-storetype', 'PKCS12', '-storepass:env', 'UNI_SIGNING_PASSWORD', '-keypass:env', 'UNI_SIGNING_PASSWORD', '-alias', 'uni', '-keyalg', 'RSA', '-keysize', '3072', '-validity', '3650', '-dname', 'CN=Uni local build')
}
Invoke-Checked "$tools\apksigner.bat" @('sign', '--v4-signing-enabled', 'false', '--ks', "$stage\signing.p12", '--ks-pass', 'env:UNI_SIGNING_PASSWORD', '--out', "$dist\Uni.apk", "$stage\aligned.apk")
if (Test-Path -LiteralPath "$dist\Uni.apk.idsig") { Remove-Item -LiteralPath "$dist\Uni.apk.idsig" }
Invoke-Checked "$tools\apksigner.bat" @('verify', '--verbose', "$dist\Uni.apk")
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$references = @('/r:System.dll', '/r:System.Core.dll', '/r:System.Security.dll', '/r:System.Drawing.dll', '/r:System.Windows.Forms.dll', '/r:System.Web.Extensions.dll', '/r:System.Management.dll')
$windowsSources = @(Get-ChildItem "$root\windows" -Filter '*.cs' | ForEach-Object FullName)
$identitySource = Join-Path $stage 'ApkIdentity.cs'
$apkHash = (Get-FileHash -LiteralPath "$dist\Uni.apk" -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText($identitySource, ('namespace Uni { internal static class ApkIdentity { internal const string Sha256 = "' + $apkHash + '"; } }'))
$windowsSources += $identitySource
Invoke-Checked $compiler (@('/nologo', '/optimize+', '/target:winexe', "/out:$dist\Uni.exe", "/win32icon:$stage\Uni.ico", '/main:Uni.Program') + $references + $windowsSources)
Copy-Item -LiteralPath "$root\windows\Uni.exe.config" -Destination "$dist\Uni.exe.config" -Force
if ($Tests) {
    Invoke-Checked $compiler @('/nologo', '/optimize+', '/target:exe', "/out:$stage\tests\AdbFixture.exe", "$root\tests\AdbFixture.cs")
    Invoke-Checked $compiler (@('/nologo', '/optimize+', '/target:exe', "/out:$stage\tests\SelfTests.exe", '/main:Uni.SelfTests') + $references + $windowsSources + @("$root\tests\SelfTests.cs", "$root\tests\HubTests.cs"))
    Copy-Item -LiteralPath "$root\windows\Uni.exe.config" -Destination "$stage\tests\SelfTests.exe.config" -Force
    Invoke-Checked "$javaHome\bin\javac.exe" @('--release', '8', '-encoding', 'UTF-8', '-d', "$stage\tests", "$root\android\src\com\uniecosystem\Wire.java", "$root\android\src\com\uniecosystem\Privacy.java", "$root\tests\WireTest.java", "$root\tests\InteropSender.java")
    foreach ($directory in @("$stage\fixture-classes", "$stage\fixture-dex", "$stage\fixture-assets")) { New-Item -ItemType Directory -Force -Path $directory | Out-Null }
    Copy-Item -LiteralPath "$stage\logo.png" -Destination "$stage\fixture-assets\sample.png"
    Invoke-Checked "$tools\aapt2.exe" @('link', '-o', "$stage\fixture.apk", '--manifest', "$root\tests\android\AndroidManifest.xml", '-I', $androidJar, '-A', "$stage\fixture-assets")
    $fixtureSources = @(Get-ChildItem "$root\tests\android" -Filter '*.java' | ForEach-Object FullName)
    $fixtureSources += @('ClipboardImages','PeerIdentity','SecureChannel','Wire' | ForEach-Object { "$root\android\src\com\uniecosystem\$_.java" })
    Invoke-Checked "$javaHome\bin\javac.exe" (@('--release', '8', '-encoding', 'UTF-8', '-cp', $androidJar, '-d', "$stage\fixture-classes") + $fixtureSources)
    Invoke-Checked "$javaHome\bin\jar.exe" @('--create', '--file', "$stage\fixture.jar", '-C', "$stage\fixture-classes", '.')
    Invoke-Checked "$javaHome\bin\java.exe" @('-cp', "$tools\lib\d8.jar", 'com.android.tools.r8.D8', '--release', '--min-api', '34', '--lib', $androidJar, '--output', "$stage\fixture-dex", "$stage\fixture.jar")
    Invoke-Checked "$javaHome\bin\jar.exe" @('--update', '--file', "$stage\fixture.apk", '--date=2000-01-01T00:00:00Z', '--no-manifest', '-C', "$stage\fixture-dex", 'classes.dex')
    Invoke-Checked "$tools\zipalign.exe" @('-f', '4', "$stage\fixture.apk", "$stage\fixture-aligned.apk")
    Invoke-Checked "$tools\apksigner.bat" @('sign', '--v4-signing-enabled', 'false', '--ks', "$stage\signing.p12", '--ks-pass', 'env:UNI_SIGNING_PASSWORD', '--out', "$stage\tests\fixture.apk", "$stage\fixture-aligned.apk")
    if (Test-Path -LiteralPath "$stage\tests\fixture.apk.idsig") { Remove-Item -LiteralPath "$stage\tests\fixture.apk.idsig" }
}
Get-Item "$dist\Uni.apk", "$dist\Uni.exe" | Select-Object Name, Length
} finally {
    Remove-Item Env:UNI_SIGNING_PASSWORD
    $password = $null
}
