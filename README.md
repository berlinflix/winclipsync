# Uni: clipboard and screenshot sync for Windows and Android

**Copy on your phone, paste on your PC, and the other way round.** Uni shares what you copy (text, links and real images) and, if you want, every new screenshot between Windows 11 and Android 14+ devices. Transfers go directly between your own devices over local Wi-Fi or Bluetooth, encrypted with TLS 1.3. No cloud, no account, no clipboard history.

[![Latest release](https://img.shields.io/github/v/release/berlinflix/clipboard-sync-windows-android?include_prereleases&label=release)](https://github.com/berlinflix/clipboard-sync-windows-android/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Android 14+](https://img.shields.io/badge/Android-14%2B-3DDC84)
![Windows 11](https://img.shields.io/badge/Windows-11-0078D4)

**[Download the latest release](https://github.com/berlinflix/clipboard-sync-windows-android/releases/latest)** · [Setup guide](SETUP.md) · [Security](SECURITY.md) · [Release notes](RELEASE_NOTES.md)

## Features

- **Works like normal copy and paste.** No share sheet and no app to open: copy as usual on one device, paste on another. Screenshots use your normal buttons or gesture.
- **Phone ↔ PC and phone ↔ phone.** Each new copy goes to every paired device. Two Android devices keep syncing with the PC switched off.
- **Real images, untouched.** Copied PNG and JPEG files travel byte for byte, with no Base64 and no recompression.
- **Optional automatic screenshots.** Grant one Screenshots folder and each new screenshot lands on your other devices' clipboards. Uni uses native file events (inotify) and never scans the folder.
- **Local and private.** Direct Wi-Fi when your devices can reach each other, Bluetooth when they can't. No relay server, account, analytics or history.
- **Secure pairing.** Devices pair once over USB, and every link uses TLS 1.3 with pinned device identities. Keys live in Android Keystore and Windows DPAPI.
- **Privacy filters.** Copies marked sensitive, password-manager sources and obvious secrets such as tokens and private keys stay on the device.
- **Tiny and battery-aware.** About 66 KB for the Android app and 84 KB for the Windows tray app, built only on platform libraries. Event-driven, with no polling and no wake locks.

## How it works

```text
Android (Uni app + USB-started clipboard helper)  <-->  Windows (Uni tray app)
          ^
          |  direct Android <--> Android link
          v
Android (Uni app + USB-started clipboard helper)

Local Wi-Fi first · Bluetooth RFCOMM fallback · TLS 1.3 with pinned identities on every link
```

Android lets only privileged code read the clipboard while another app is in front. Uni therefore starts a small clipboard helper from your trusted PC over USB (ADB). The background service, receiving and screenshots all run in the normal app.

## Quick start

1. **Windows:** download `Uni-0.5-preview-windows.zip` from [Releases](https://github.com/berlinflix/clipboard-sync-windows-android/releases/latest), extract it to a permanent folder and run `Uni.exe`. Install Google's [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools); Uni looks for `adb` under `ANDROID_HOME` or `%LOCALAPPDATA%\Android\Sdk\platform-tools`.
2. **Android:** enable USB debugging, install `Uni-0.5-preview.apk`, open Uni and tap **Allow USB setup for 60 seconds**.
3. Connect the phone by USB and choose **Pair USB device** in Uni's tray menu. On the phone, tap **Enable background sync**. Then choose **Restart Android clipboard helper** on the PC and unplug.
4. Copy something. It's on your other devices.

Optionally, pair two Android devices directly with **Pair Android devices over USB**, allow Uni on your *Private* home Wi-Fi for fast transfers, and turn on **Automatic screenshots**. Full instructions are in [SETUP.md](SETUP.md).

## Good to know

- **After an Android reboot,** restart the clipboard helper over USB from the tray menu. It handles one or both phones plugged in, and pairings stay saved.
- **Wi-Fi is fast; Bluetooth is a fallback.** Images over Bluetooth can take many seconds (about 20 KB/s measured). Windows accepts Uni's Wi-Fi connections only on networks you mark Private.
- **OnePlus/OxygenOS screenshots** become readable only when the screenshot preview closes, about 5 s after capture. Turning the preview off brings that down to about half a second.
- **The Windows app is unsigned** in this preview, so SmartScreen may warn. Check downloads against `SHA256SUMS.txt`.
- **Filters are best effort.** Unmarked secrets and private screenshots can still sync, so pause Uni before copying private material.
- **Tested on** Windows 11, OnePlus Pad Go 2 (OxygenOS 16) and Nothing Phone (1) (Android 15).

## Build from source

Use PowerShell 7 in STA mode, Windows' .NET Framework 4.8, Android SDK platform and build-tools 36, and the Android Studio Java runtime. `ANDROID_HOME` and `JAVA_HOME` override their default paths. The build uses installed platform libraries.

```powershell
pwsh -STA -File .\build.ps1
pwsh -STA -File .\test.ps1
```

Keep `dist/Uni.exe` and `dist/Uni.exe.config` together and use the matching `dist/Uni.apk`. The Android vector also supplies the generated Windows executable and tray icon. `test-android.ps1` is for an owned development emulator. The physical test fixture uses synthetic data and is excluded from the release.

Exit Uni before running `./release.ps1`. The script tests the build, verifies the APK signer and embedded APK digest, and writes the allowlisted package and checksums to `dist/releases/`. Use `-SkipBuild` only to package the exact artifacts from a completed test run. Keep the license with the APK when redistributing it. Keep `.build/` and local signing material private.

The project's scope and verification gates are recorded in the [plan](ECOSYSTEM_PLAN.md), with [validation](TESTING.md) and [battery](BATTERY.md) notes. It follows the [Ponytail](https://github.com/DietrichGebert/ponytail) guidance: the smallest code that fully does the job.

## Contributing

Issues and pull requests are welcome, especially test reports from other Android devices and Windows setups. If Uni is useful to you, a star helps other people find it.

## License

[MIT](LICENSE)
