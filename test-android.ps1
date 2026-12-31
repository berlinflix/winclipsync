param([string]$Serial = 'emulator-5580', [switch]$SkipBuild, [switch]$Screenshots)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-\d+$') { throw 'This test only runs on an emulator, not a personal device.' }
if (!$SkipBuild) { & "$PSScriptRoot\build.ps1" -Tests }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
function Invoke-Adb([string[]]$CommandArguments) {
    $result = & $adb -s $Serial @CommandArguments
    if ($LASTEXITCODE -ne 0) { throw ('ADB failed: ' + $CommandArguments[0]) }
    return $result
}
$clock = ((Invoke-Adb @('shell', 'date', '+%s')) -join '').Trim()
$emulatorTime = 0L
if (![long]::TryParse($clock, [ref]$emulatorTime) -or [Math]::Abs([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() - $emulatorTime) -gt 55) {
    throw 'Emulator clock differs from the PC by over 55 seconds or could not be read. Clipboard expiry checks need aligned clocks; no clock was changed.'
}
function Tap-Text([string]$Text, [int]$WaitSeconds = 0) {
    $until = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
    do {
        $dump = (Invoke-Adb @('shell', 'uiautomator', 'dump', '/data/local/tmp/winclipsync-test-ui.xml')) -join ''
        if ($dump -match 'dumped to:') {
            [xml]$tree = (Invoke-Adb @('exec-out', 'cat', '/data/local/tmp/winclipsync-test-ui.xml')) -join "`n"
            $node = $tree.SelectNodes('//node') | Where-Object { $_.text -eq $Text -and $_.enabled -eq 'true' } | Select-Object -First 1
            if ($node) { break }
        }
        if ($WaitSeconds -gt 0) { Start-Sleep -Milliseconds 200 }
    } while ([DateTime]::UtcNow -lt $until)
    if (!$node -or $node.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw "Button not found: $Text" }
    $tapX = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
    $tapY = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
    $script:lastTapStarted = [Diagnostics.Stopwatch]::GetTimestamp()
    Invoke-Adb @('shell', 'input', 'tap', "$tapX", "$tapY") | Out-Null
}
function Read-FixtureResult {
    Invoke-Adb @('shell', 'uiautomator', 'dump', '/data/local/tmp/winclipsync-test-ui.xml') | Out-Null
    (Invoke-Adb @('exec-out', 'cat', '/data/local/tmp/winclipsync-test-ui.xml')) -join ''
}
function Get-ScreenshotGrants {
    $permissions = (Invoke-Adb @('shell', 'dumpsys', 'activity', 'permissions')) -join "`n"
    if ($permissions -notmatch 'ACTIVITY MANAGER URI PERMISSIONS') { throw 'Could not inspect Android URI grants' }
    $entry = [regex]::Match($permissions, ('(?m)^ *\* UID {0} holds:[\s\S]*?(?=^ *\* UID |\z)' -f $appUid))
    $entry.Value -split "`n" | Select-String 'com\.android\.externalstorage\.documents' -Context 0,2
}
function Assert-ScreenshotGrant {
    $until = [DateTime]::UtcNow.AddSeconds(5)
    do {
        $grants = @(Get-ScreenshotGrants)
        $readOnly = $grants.Count -eq 1 -and $grants[0].Line -match '/tree/primary%3APictures%2FScreenshots\s+\[user 0\]\s+\[prefix\]' -and ($grants[0].Context.PostContext -join ' ') -match '\bmode=0x1\s+owned=0x0\s+global=0x0\s+persistable=0x1\s+persisted=0x1\b'
        if ($readOnly) { return }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $until)
    throw 'Expected only the exact Screenshots tree with a persisted read-only grant'
}
function Wait-ScreenshotReady {
    $until = [DateTime]::UtcNow.AddSeconds(12)
    do {
        $state = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
        if ($state -match 'Screenshot sync ready') { return }
        Start-Sleep -Milliseconds 200
    } while ([DateTime]::UtcNow -lt $until)
    throw 'Screenshot watcher did not baseline the selected folder'
}
function Assert-AndroidCopies([int]$Count, [string]$Failure) {
    if (@(Get-Content "$directory\android-received.txt").Count -ne $Count) { throw $Failure }
}
function Get-WinClipSyncNotificationWhen {
    $record = (Invoke-Adb @('shell', "cmd notification get '0|com.winclipsync|1|null|$appUid'")) -join "`n"
    if ($record -notmatch '(?m)^\s*when=(\d+)(?:/|\s|$)') { throw 'WinClipSync foreground notification is missing' }
    return [long]$Matches[1]
}
function Set-TestPairing([string]$Configuration) {
    $request = [Guid]::NewGuid().ToString('N')
    $config = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($Configuration)) | ConvertFrom-Json -AsHashtable
    $body = @{ request = $request; config = $config } | ConvertTo-Json -Depth 4 -Compress
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $adb
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($argument in @('-s', $Serial, 'shell', '-T', 'content', 'write', '--uri', 'content://com.winclipsync.bridge/pc-setup')) { $start.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $output = $process.StandardOutput.ReadToEndAsync()
        $errors = $process.StandardError.ReadToEndAsync()
        $process.StandardInput.Write($body)
        $process.StandardInput.Close()
        if (!$process.WaitForExit(20000)) { $process.Kill(); throw 'Test pairing timed out' }
        if ($process.ExitCode -ne 0) { throw 'USB setup pipe rejected test setup' }
    } finally { $process.Dispose() }
    $deadline = [DateTime]::UtcNow.AddSeconds(5)
    do {
        $result = (Invoke-Adb @('shell','content','call','--uri','content://com.winclipsync.bridge','--method','setupResult','--arg',$request)) -join ''
        if ($result -match "\brequest=$request\b" -and $result -match '\bresult=1(?:\D|$)') { return }
        if ($result -match "\brequest=$request\b" -and $result -match '\bresult=0(?:\D|$)') { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'USB test pairing did not commit'
}
$directory = Join-Path "$PSScriptRoot\.build\tests" ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $directory | Out-Null
$arguments = @($directory, '--android')
if ($Screenshots) { $arguments += '--screenshots' }
$server = Start-Process -FilePath "$PSScriptRoot\.build\tests\SelfTests.exe" -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput "$directory\server.out" -RedirectStandardError "$directory\server.err"
try {
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    while (!(Test-Path "$directory\android-config.txt") -and !$server.HasExited -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (!(Test-Path "$directory\android-config.txt")) { Get-Content "$directory\server.err"; throw 'Android test receiver did not start' }
    Invoke-Adb @('install', '-r', "$PSScriptRoot\dist\WinClipSync.apk") | Out-Null
    Invoke-Adb @('install', '-r', "$PSScriptRoot\.build\tests\fixture.apk") | Out-Null
    foreach ($permission in @('POST_NOTIFICATIONS', 'BLUETOOTH_CONNECT')) {
        Invoke-Adb @('shell', 'pm', 'grant', 'com.winclipsync', "android.permission.$permission") | Out-Null
    }
    Invoke-Adb @('shell', 'am', 'force-stop', 'com.winclipsync') | Out-Null
    Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync/.SetupActivity') | Out-Null
    $config = [IO.File]::ReadAllText("$directory\android-config.txt")
    Tap-Text 'Allow setup for 60 seconds'
    $wrongIdentity = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($config)) | ConvertFrom-Json -AsHashtable
    $wrongIdentity.pin = $(if ($wrongIdentity.pin[0] -eq '0') { '1' } else { '0' }) + $wrongIdentity.pin.Substring(1)
    Set-TestPairing ([Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(($wrongIdentity | ConvertTo-Json -Compress))))
    Tap-Text 'Enable background sync'
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    do {
        $status = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
        if ($status -match 'Secure connection rejected') { break }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($status -notmatch 'Secure connection rejected') { throw 'Android did not reject the wrong PC certificate pin' }
    Tap-Text 'Allow setup for 60 seconds'
    Set-TestPairing $config
    Tap-Text 'Enable background sync'
    $networkDeadline = [DateTime]::UtcNow.AddSeconds(20)
    do {
        $status = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
        $connections = @(Get-NetTCPConnection -OwningProcess $server.Id -LocalPort 42173 -State Established -ErrorAction SilentlyContinue)
        if ($status -match 'Connected securely to PC' -and $connections.Count -eq 1) { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $networkDeadline)
    if ($status -notmatch 'Connected securely to PC' -or $connections.Count -ne 1) { throw 'Emulator did not establish one authenticated Wi-Fi connection before the radio test' }
    $previousPort = $connections[0].RemotePort
    Invoke-Adb @('shell', 'svc', 'wifi', 'disable') | Out-Null
    $offlineDeadline = [DateTime]::UtcNow.AddSeconds(10)
    do {
        $wifiState = (Invoke-Adb @('shell', 'cmd', 'wifi', 'status')) -join ''
        if ($wifiState -match 'Wifi is disabled') { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $offlineDeadline)
    if ($wifiState -notmatch 'Wifi is disabled') { throw 'Emulator Wi-Fi radio did not turn off' }
    Start-Sleep -Seconds 1
    Invoke-Adb @('shell', 'svc', 'wifi', 'enable') | Out-Null
    $networkDeadline = [DateTime]::UtcNow.AddSeconds(15)
    do {
        $status = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
        $connections = @(Get-NetTCPConnection -OwningProcess $server.Id -LocalPort 42173 -State Established -ErrorAction SilentlyContinue | Where-Object RemotePort -ne $previousPort)
        if ($status -match 'Connected securely to PC' -and $connections.Count -gt 0) { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $networkDeadline)
    if ($status -notmatch 'Connected securely to PC' -or $connections.Count -eq 0) { throw 'Wi-Fi did not reconnect promptly after its emulator radio cycle' }
    Write-Output 'Emulator Wi-Fi reconnect passed before clipboard-helper startup.'
    $status = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
    if ($status -notmatch 'active=true' -or $status -notmatch 'enabled=true') { throw 'Android service was not ready for clipboard setup' }
    $apk = ((Invoke-Adb @('shell', 'pm', 'path', 'com.winclipsync')) -join '').Trim().Substring(8)
    $digest = ((Invoke-Adb @('shell', 'sha256sum', $apk)) -join '').Trim()
    $expectedHash = (Get-FileHash -LiteralPath "$PSScriptRoot\dist\WinClipSync.apk" -Algorithm SHA256).Hash
    if ($digest -notmatch '^([a-fA-F0-9]{64})\s+/' -or $Matches[1] -ne $expectedHash) { throw 'Installed APK did not match this PC build' }
    $package = (Invoke-Adb @('shell', 'cmd', 'package', 'list', 'packages', '-U', 'com.winclipsync')) -join ''
    if ($package -notmatch 'uid:(\d+)') { throw 'No Android app UID' }
    $appUid = $Matches[1]
    $startHelper = "CLASSPATH='$apk' nohup app_process / --nice-name=clipsync.helper com.winclipsync.ClipboardBridge $appUid >/data/local/tmp/winclipsync-helper-test.log 2>&1 </dev/null &"
    function Wait-Helper([bool]$Connected) {
        $expected = if ($Connected) { 'true' } else { 'false' }
        $until = [DateTime]::UtcNow.AddSeconds(10)
        do {
            $state = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
            if ($state -match '\bactive=true\b' -and $state -match "\bhelper=$expected\b" -and
                    ($Connected -or $state -match 'USB helper stopped')) { return }
            Start-Sleep -Milliseconds 200
        } while ([DateTime]::UtcNow -lt $until)
        throw "Clipboard helper did not report connected=$expected"
    }
    Invoke-Adb @('shell', $startHelper) | Out-Null
    Wait-Helper $true
    $helperPid = ((Invoke-Adb @('shell', 'pidof', 'clipsync.helper')) -join '').Trim()
    if ($helperPid -notmatch '^\d+$') { throw 'Expected one emulator clipboard helper' }
    $notificationBefore = Get-WinClipSyncNotificationWhen
    Invoke-Adb @('shell', 'kill', $helperPid) | Out-Null
    Wait-Helper $false
    if ((Get-WinClipSyncNotificationWhen) -le $notificationBefore) { throw 'Helper disconnection did not refresh the notification' }
    Invoke-Adb @('shell', $startHelper) | Out-Null
    Wait-Helper $true
    Write-Output 'Clipboard helper loss and recovery reported without restarting WinClipSync.'
    Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync.fixture/.CopyActivity') | Out-Null
    Tap-Text 'Copy test text'
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while (!(Test-Path "$directory\android-received.txt") -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (!(Test-Path "$directory\android-received.txt")) {
        Invoke-Adb @('shell', 'cat', '/data/local/tmp/winclipsync-helper-test.log')
        Invoke-Adb @('logcat', '-d', '-t', '50', '-s', 'AndroidRuntime')
        throw 'Background clipboard did not arrive'
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    while (!(Test-Path "$directory\android-stale-sent.ok") -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (!(Test-Path "$directory\android-stale-sent.ok")) { throw 'Stale-copy regression did not start' }
    Start-Sleep -Milliseconds 500
    Tap-Text 'Check stale copy blocked'
    Invoke-Adb @('shell', 'uiautomator', 'dump', '/data/local/tmp/winclipsync-test-ui.xml') | Out-Null
    if (((Invoke-Adb @('exec-out', 'cat', '/data/local/tmp/winclipsync-test-ui.xml')) -join '') -notmatch 'STALE COPY BLOCKED') { throw 'An older PC copy overwrote a newer Android copy' }
    [IO.File]::WriteAllText("$directory\android-stale-verified.ok", 'verified')
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    while (!(Test-Path "$directory\android-fresh-sent.ok") -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (!(Test-Path "$directory\android-fresh-sent.ok")) { throw 'Fresh PC copy did not start' }
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    do {
        $status = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
        if ($status -match 'Received from PC over Wi-Fi') { break }
        Start-Sleep -Milliseconds 200
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($status -notmatch 'Received from PC over Wi-Fi') { throw 'Android did not confirm receipt of the fresh PC copy' }
    Tap-Text 'Check received clipboard'
    Invoke-Adb @('shell', 'uiautomator', 'dump', '/data/local/tmp/winclipsync-test-ui.xml') | Out-Null
    if (((Invoke-Adb @('exec-out', 'cat', '/data/local/tmp/winclipsync-test-ui.xml')) -join '') -notmatch 'TEXT OK') { throw 'PC-to-Android text was not pasted' }
    Tap-Text 'Copy test image'
    $imageStarted = $script:lastTapStarted
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while (@(Get-Content "$directory\android-received.txt").Count -lt 2 -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (@(Get-Content "$directory\android-received.txt").Count -lt 2) { throw 'Copied image did not reach Windows' }
    Start-Sleep -Seconds 1
    Tap-Text 'Check received clipboard'
    Invoke-Adb @('shell', 'uiautomator', 'dump', '/data/local/tmp/winclipsync-test-ui.xml') | Out-Null
    if (((Invoke-Adb @('exec-out', 'cat', '/data/local/tmp/winclipsync-test-ui.xml')) -join '') -notmatch 'IMAGE OK') { throw 'PC-to-Android image was not pasted byte-for-byte' }
    Tap-Text 'Copy sensitive test'
    Start-Sleep -Seconds 1
    if (@(Get-Content "$directory\android-received.txt").Count -ne 2) { throw 'Sensitive clipboard entry was forwarded' }
    $helperBefore = ((Invoke-Adb @('shell', 'pidof', 'clipsync.helper')) -join '').Trim()
    Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync/.SetupActivity') | Out-Null
    Tap-Text 'Pause'
    $status = (Invoke-Adb @('shell', 'content', 'call', '--uri', 'content://com.winclipsync.bridge', '--method', 'status')) -join ''
    if ($status -notmatch 'active=true' -or $status -notmatch 'enabled=false') { throw 'Pause did not keep a disabled, resumable service' }
    [IO.File]::WriteAllText("$directory\android-paused.ok", 'paused')
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    while (!(Test-Path "$directory\android-paused-sent.ok") -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (!(Test-Path "$directory\android-paused-sent.ok")) { throw 'Paused PC-to-Android check did not start' }
    Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync.fixture/.CopyActivity') | Out-Null
    Tap-Text 'Copy test text'
    Start-Sleep -Seconds 1
    Tap-Text 'Check stale copy blocked'
    Invoke-Adb @('shell', 'uiautomator', 'dump', '/data/local/tmp/winclipsync-test-ui.xml') | Out-Null
    if (((Invoke-Adb @('exec-out', 'cat', '/data/local/tmp/winclipsync-test-ui.xml')) -join '') -notmatch 'STALE COPY BLOCKED') { throw 'A PC copy was applied while paused' }
    if (@(Get-Content "$directory\android-received.txt").Count -ne 2) { throw 'A local copy was sent while paused' }
    Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync/.SetupActivity') | Out-Null
    Tap-Text 'Enable background sync'
    $helperAfter = ((Invoke-Adb @('shell', 'pidof', 'clipsync.helper')) -join '').Trim()
    if ($helperBefore -ne $helperAfter) { throw 'Pause/resume lost the clipboard helper' }
    Start-Sleep -Seconds 1
    if (@(Get-Content "$directory\android-received.txt").Count -ne 2) { throw 'Resume replayed a copy made while paused' }
    $notificationBefore = Get-WinClipSyncNotificationWhen
    Tap-Text 'Enable background sync'
    $notificationDeadline = [DateTime]::UtcNow.AddSeconds(5)
    do {
        $notificationAfter = Get-WinClipSyncNotificationWhen
        if ($notificationAfter -gt $notificationBefore) { break }
        Start-Sleep -Milliseconds 200
    } while ([DateTime]::UtcNow -lt $notificationDeadline)
    if ($notificationAfter -le $notificationBefore) { throw 'Enable did not repost its notification while already enabled' }
    if ($helperAfter -ne ((Invoke-Adb @('shell', 'pidof', 'clipsync.helper')) -join '').Trim()) { throw 'Repeated Enable restarted the clipboard helper' }
    Write-Output 'Repeated Enable reposted its notification without restarting the clipboard helper.'
    [IO.File]::WriteAllText("$directory\android-resume-allowed.ok", 'ready')
    Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync.fixture/.CopyActivity') | Out-Null
    Tap-Text 'Copy test text'
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    while (@(Get-Content "$directory\android-received.txt").Count -lt 3 -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 100 }
    if (@(Get-Content "$directory\android-received.txt").Count -ne 3) { throw 'Fresh clipboard sync did not resume without USB setup' }
    if ($Screenshots) {
        $sample = "$PSScriptRoot\.build\fixture-assets\sample.png"
        $testId = [Guid]::NewGuid().ToString('N')
        $source = "/data/local/tmp/winclipsync-screenshot-$testId.png"
        $folder = '/sdcard/Pictures/Screenshots'
        $prefix = "Screenshot_uni_test_$testId"
        $old = "$folder/${prefix}_old.png"
        $fresh = "$folder/${prefix}_fresh.png"
        $saving = "$folder/.pending-123-${prefix}_fresh.png"
        $paused = "$folder/${prefix}_paused.png"
        $sleeping = "$folder/${prefix}_sleeping.png"
        $superseded = "$folder/.pending-123-${prefix}_superseded.png"
        $supersededFinal = "$folder/${prefix}_superseded.png"
        $disabled = "$folder/${prefix}_disabled.png"
        $outside = "/sdcard/Pictures/${prefix}_outside.png"
        $nativeFile = $null
        $nativeExtras = @()
        try {
            Invoke-Adb @('shell', 'mkdir', '-p', $folder) | Out-Null
            Invoke-Adb @('push', $sample, $source) | Out-Null
            Invoke-Adb @('shell', 'cp', $source, $old) | Out-Null
            Start-Sleep -Milliseconds 500
            Assert-AndroidCopies 3 'Screenshots synced with the feature off'
            if (@(Get-ScreenshotGrants).Count -ne 0) { throw 'WinClipSync had a storage grant before opting in' }
            Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync/.SetupActivity') | Out-Null
            Tap-Text 'Automatic screenshots'
            Tap-Text 'Use this folder' 10
            Tap-Text 'Allow' 10
            Wait-ScreenshotReady
            Assert-ScreenshotGrant
            Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync.fixture/.CopyActivity') | Out-Null
            [IO.File]::WriteAllText("$directory\android-screenshot-baseline.ok", 'ready')
            Tap-Text 'Check received clipboard'
            if ((Read-FixtureResult) -notmatch 'IMAGE OK') { throw 'Could not seed the source clipboard with a received image' }
            Invoke-Adb @('shell', 'cp', $source, $outside) | Out-Null
            $firstBytes = (Get-Item -LiteralPath $sample).Length - 12
            Invoke-Adb @('shell', "head -c $firstBytes '$source' > '$saving'") | Out-Null
            Start-Sleep -Milliseconds 650
            Assert-AndroidCopies 3 'An old, out-of-folder, or partial screenshot was sent'
            Invoke-Adb @('shell', "tail -c 12 '$source' >> '$saving'") | Out-Null
            Start-Sleep -Milliseconds 5100
            Assert-AndroidCopies 3 'A pending screenshot was sent before its final rename'
            Invoke-Adb @('shell', 'mv', $saving, $fresh) | Out-Null
            $until = [DateTime]::UtcNow.AddSeconds(10)
            while (@(Get-Content "$directory\android-received.txt").Count -lt 4 -and [DateTime]::UtcNow -lt $until) { Start-Sleep -Milliseconds 100 }
            Assert-AndroidCopies 4 'Completed screenshot did not reach the receiver exactly once'
            Tap-Text 'Check received clipboard'
            if ((Read-FixtureResult) -notmatch 'IMAGE OK') { throw 'Screenshot transfer changed or deleted the source clipboard image' }
            Invoke-Adb @('shell', "head -c $firstBytes '$source' > '$superseded'") | Out-Null
            Start-Sleep -Milliseconds 650
            Tap-Text 'Copy sensitive test'
            Invoke-Adb @('shell', "tail -c 12 '$source' >> '$superseded'") | Out-Null
            Invoke-Adb @('shell', 'mv', $superseded, $supersededFinal) | Out-Null
            Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync/.SetupActivity') | Out-Null
            Tap-Text 'Pause'
            Assert-AndroidCopies 4 'A newer clipboard item did not supersede screenshot preparation'
            Invoke-Adb @('shell', 'cp', $source, $paused) | Out-Null
            Start-Sleep -Milliseconds 500
            Tap-Text 'Enable background sync'
            Wait-ScreenshotReady
            Start-Sleep -Milliseconds 500
            Assert-AndroidCopies 4 'A paused screenshot was sent or replayed'
            $beforeSleep = @(Get-NetTCPConnection -OwningProcess $server.Id -LocalPort 42173 -State Established -ErrorAction SilentlyContinue)
            if ($beforeSleep.Count -ne 1) { throw 'Expected one authenticated Wi-Fi session before display sleep' }
            $beforeSleepPort = $beforeSleep[0].RemotePort
            Invoke-Adb @('shell', 'input', 'keyevent', 'KEYCODE_SLEEP') | Out-Null
            try {
                $until = [DateTime]::UtcNow.AddSeconds(5)
                do {
                    $power = (Invoke-Adb @('shell', 'dumpsys', 'power')) -join ''
                    if ($power -match '\bmWakefulness=(Asleep|Dozing)\b') { break }
                    Start-Sleep -Milliseconds 100
                } while ([DateTime]::UtcNow -lt $until)
                if ($power -notmatch '\bmWakefulness=(Asleep|Dozing)\b') { throw 'Emulator did not enter a noninteractive state' }
                Invoke-Adb @('shell', 'cp', $source, $sleeping) | Out-Null
                Start-Sleep -Milliseconds 500
                Assert-AndroidCopies 4 'A screenshot was sent while the display was off'
                [IO.File]::WriteAllText("$directory\android-disconnect.ok", 'ready')
                $until = [DateTime]::UtcNow.AddSeconds(6)
                do {
                    $connections = @(Get-NetTCPConnection -OwningProcess $server.Id -LocalPort 42173 -State Established -ErrorAction SilentlyContinue)
                    if (@($connections | Where-Object RemotePort -ne $beforeSleepPort).Count -gt 0) { throw 'WinClipSync reconnected to the PC while the display was off' }
                    Start-Sleep -Milliseconds 100
                } while ([DateTime]::UtcNow -lt $until)
                if ($connections.Count -ne 0 -or !(Test-Path "$directory\android-disconnected.ok")) { throw 'Receiver did not drop the test connection during display sleep' }
                if (((Invoke-Adb @('shell', 'dumpsys', 'power')) -join '') -notmatch '\bmWakefulness=(Asleep|Dozing)\b') { throw 'Display woke during reconnect observation' }
            } finally {
                Invoke-Adb @('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP') | Out-Null
                Invoke-Adb @('shell', 'wm', 'dismiss-keyguard') | Out-Null
            }
            $until = [DateTime]::UtcNow.AddSeconds(15)
            do {
                $connections = @(Get-NetTCPConnection -OwningProcess $server.Id -LocalPort 42173 -State Established -ErrorAction SilentlyContinue | Where-Object RemotePort -ne $beforeSleepPort)
                if ($connections.Count -eq 1) { break }
                Start-Sleep -Milliseconds 100
            } while ([DateTime]::UtcNow -lt $until)
            if ($connections.Count -ne 1) { throw 'PC Wi-Fi did not reconnect after waking the display' }
            Assert-AndroidCopies 4 'Waking the screen replayed a screenshot'
            Write-Output 'After the PC dropped its Wi-Fi session, WinClipSync waited for display wake before reconnecting.'
            Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync.fixture/.CopyActivity') | Out-Null
            $beforeCapture = @(Invoke-Adb @('shell', 'ls', '-1', $folder))
            [IO.File]::WriteAllText("$directory\android-native-screenshot.ok", 'ready')
            Invoke-Adb @('shell', 'input', 'keyevent', 'KEYCODE_SYSRQ') | Out-Null
            $until = [DateTime]::UtcNow.AddSeconds(12)
            do {
                $name = @(Invoke-Adb @('shell', 'ls', '-1', $folder) | Where-Object { $_ -match '^Screenshot[A-Za-z0-9_.-]*\.(png|jpe?g)$' -and $_ -notin $beforeCapture })
                if ($name.Count -eq 1 -and (Test-Path "$directory\android-native-screenshot.sha256")) { break }
                Start-Sleep -Milliseconds 200
            } while ([DateTime]::UtcNow -lt $until)
            if ($name.Count -eq 1) { $nativeFile = "$folder/$($name[0])" }
            if (!$nativeFile -or !(Test-Path "$directory\android-native-screenshot.sha256")) { throw 'SystemUI screenshot did not arrive through the folder grant' }
            $nativeHash = ((Invoke-Adb @('shell', 'sha256sum', $nativeFile)) -join '').Split(' ')[0]
            if ($nativeHash -ne [IO.File]::ReadAllText("$directory\android-native-screenshot.sha256")) { throw 'SystemUI screenshot bytes changed' }
            Assert-AndroidCopies 5 'SystemUI screenshot did not arrive exactly once'
            Invoke-Adb @('shell', 'am', 'start', '-W', '-n', 'com.winclipsync/.SetupActivity') | Out-Null
            Tap-Text 'Automatic screenshots' 10
            if (@(Get-ScreenshotGrants).Count -ne 0) { throw 'Disabling screenshot sync retained a storage grant' }
            Invoke-Adb @('shell', 'cp', $source, $disabled) | Out-Null
            Start-Sleep -Seconds 1
            Assert-AndroidCopies 5 'A screenshot was sent after disabling access'
            for ($cycle = 1; $cycle -le 3; $cycle++) {
                Tap-Text 'Automatic screenshots' 10
                Tap-Text 'Use this folder' 10
                Tap-Text 'Allow' 10
                Wait-ScreenshotReady
                Assert-ScreenshotGrant
                $beforeCapture = @(Invoke-Adb @('shell', 'ls', '-1', $folder))
                Invoke-Adb @('shell', 'input', 'keyevent', 'KEYCODE_SYSRQ') | Out-Null
                $until = [DateTime]::UtcNow.AddSeconds(12)
                do {
                    $newName = @(Invoke-Adb @('shell', 'ls', '-1', $folder) | Where-Object { $_ -match '^Screenshot[A-Za-z0-9_.-]*\.(png|jpe?g)$' -and $_ -notin $beforeCapture })
                    if ($newName.Count -eq 1 -and @(Get-Content "$directory\android-received.txt").Count -ge (5 + $cycle)) { break }
                    Start-Sleep -Milliseconds 200
                } while ([DateTime]::UtcNow -lt $until)
                if ($newName.Count -ne 1) { throw "Native screenshot missing after toggle cycle $cycle" }
                $newFile = "$folder/$($newName[0])"
                $nativeExtras += $newFile
                Assert-AndroidCopies (5 + $cycle) "Screenshot did not arrive once after toggle cycle $cycle"
                $newHash = ((Invoke-Adb @('shell', 'sha256sum', $newFile)) -join '').Split(' ')[0]
                if ($newHash -ne [IO.File]::ReadAllText("$directory\android-native-screenshot.sha256")) { throw "Image bytes changed after toggle cycle $cycle" }
                Tap-Text 'Automatic screenshots' 10
                if (@(Get-ScreenshotGrants).Count -ne 0) { throw "Folder grant retained after toggle cycle $cycle" }
            }
            Write-Output 'Three screenshot off/on cycles passed with exact images and read-only grant release.'
            Write-Output 'Automatic screenshots passed: byte-exact native SystemUI capture, exact read-only grant, completed PNG only, source clipboard preservation, ordering, pause, display sleep, and grant release.'
        } finally {
            Invoke-Adb @('shell', 'rm', '-f', $source, $old, $fresh, $saving, $paused, $sleeping, $superseded, $supersededFinal, $disabled, $outside) | Out-Null
            if ($nativeFile) { Invoke-Adb @('shell', 'rm', '-f', $nativeFile) | Out-Null }
            foreach ($extra in $nativeExtras) { Invoke-Adb @('shell', 'rm', '-f', $extra) | Out-Null }
        }
    }
    [IO.File]::WriteAllText("$directory\android-verified.ok", 'verified')
    if (!$server.WaitForExit(5000)) { throw 'Android test server did not finish' }
    Get-Content "$directory\server.out"
    Get-Content "$directory\android-received.txt"
    $receivedAt = [long][IO.File]::ReadAllText("$directory\android-image-timing.txt")
    $imageMilliseconds = [Math]::Round(($receivedAt - $imageStarted) * 1000.0 / [Diagnostics.Stopwatch]::Frequency)
    if ($imageMilliseconds -lt 0) { throw 'Invalid benchmark clock' }
    Write-Output ("Synthetic image tap-to-Windows-receiver upper bound: {0} ms (single PC clock; includes ADB/test-app overhead, excludes Windows clipboard publication)." -f $imageMilliseconds)
    if ($server.ExitCode -ne 0) { Get-Content "$directory\server.err"; throw 'Android checks failed' }
} finally {
    if (!$server.HasExited) { $server.Kill() }
}
