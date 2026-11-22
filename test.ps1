$ErrorActionPreference = 'Stop'
& "$PSScriptRoot\build.ps1" -Tests
if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Program Files\Android\Android Studio\jbr' }
& "$javaHome\bin\java.exe" -cp "$PSScriptRoot\.build\tests" WireTest
if ($LASTEXITCODE -ne 0) { throw 'Java wire checks failed' }
$testDirectory = Join-Path "$PSScriptRoot\.build\tests" ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testDirectory | Out-Null
$server = Start-Process -FilePath "$PSScriptRoot\.build\tests\SelfTests.exe" -ArgumentList @($testDirectory, '--interop') -WindowStyle Hidden -PassThru -RedirectStandardOutput "$testDirectory\server.out" -RedirectStandardError "$testDirectory\server.err"
try {
    $pairing = Join-Path $testDirectory 'interop.properties'
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    while (!(Test-Path $pairing) -and !$server.HasExited -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (!(Test-Path $pairing)) { Get-Content "$testDirectory\server.err"; throw 'Windows self-checks failed before interoperability check' }
    & "$javaHome\bin\java.exe" -cp "$PSScriptRoot\.build\tests" InteropSender $pairing
    if ($LASTEXITCODE -ne 0) { throw 'Java interoperability check failed' }
    if (!$server.WaitForExit(10000)) { throw 'Windows checks did not finish' }
    Get-Content "$testDirectory\server.out"
    if ($server.ExitCode -ne 0) { Get-Content "$testDirectory\server.err"; throw 'Windows checks failed' }
} finally {
    if (!$server.HasExited) { $server.Kill() }
}
