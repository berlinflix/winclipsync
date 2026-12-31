<p align="center"><img src="docs/logo.svg" width="128" alt="WinClipSync logo: a clipboard held by an Android-style clip, with a Windows-colored ribbon and two sync arrows"></p>

# WinClipSync: clipboard sync between Windows and Android

**Copy on your Android phone, paste on your Windows PC, and the other way round.** WinClipSync syncs text, links and real images, and if you want, every new screenshot, between Windows 11 and Android 14+ devices. Copies travel directly between your own devices over local Wi-Fi or Bluetooth, encrypted end to end. No cloud, no account, no ads, no tracking.

[![Latest release](https://img.shields.io/github/v/release/berlinflix/clipboard-sync-windows-android?include_prereleases&label=release)](https://github.com/berlinflix/clipboard-sync-windows-android/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Android 14+](https://img.shields.io/badge/Android-14%2B-3DDC84)
![Windows 11](https://img.shields.io/badge/Windows-11-0078D4)

**[Download](https://github.com/berlinflix/clipboard-sync-windows-android/releases/latest)** · [Install](#install) · [Troubleshooting](#troubleshooting) · [Setup guide](SETUP.md) · [Security](SECURITY.md) · [Changelog](RELEASE_NOTES.md)

> [!IMPORTANT]
> **Set your Wi-Fi network to Private in Windows.** WinClipSync syncs over Wi-Fi only on networks that Windows marks as **Private**. Open **Settings → Network & internet → Wi-Fi**, select your network and choose **Private network**. On **Public** networks it falls back to Bluetooth, which is much slower for images.

## Features

- **Normal copy and paste.** Copy as usual on one device, paste on another. No share sheet and no app to open.
- **Phone ↔ PC and phone ↔ phone.** Each new copy goes to every paired device. Two Android devices keep syncing with the PC switched off.
- **Real images, untouched.** Copied PNG and JPEG images arrive byte for byte, with no recompression.
- **Optional automatic screenshots.** Turn it on, pick your Screenshots folder, and each new screenshot lands on your other devices' clipboards.
- **Local and private.** Wi-Fi when your devices can reach each other, Bluetooth when they can't. No relay server, account, analytics or clipboard history.
- **Secure pairing.** Devices pair once over USB, and every connection uses TLS 1.3 with pinned device keys.
- **Privacy filters.** Copies marked sensitive, password-manager copies and obvious secrets such as tokens and private keys stay on the device they came from.

## Lightweight by design

WinClipSync stays out of the way when you are not copying anything.

- **Tiny.** The Android app is about 70 KB and the Windows app about 90 KB. Both use only the operating system's own libraries: no SDKs, no ad or analytics code.
- **Sleeps until you copy.** It reacts to clipboard and file events from the system. There is no clipboard polling, no folder scanning, no wake lock, no alarm and no scheduled background job.
- **Quiet network.** Idle connections send no keep-alive traffic. When a phone's screen turns off, WinClipSync stops reconnecting, discovery and screenshot work until the screen comes back on.
- **Measured.** In short samples on an earlier build, the Android app used 10–20 ms of CPU time over 31 seconds and the Windows app 16 ms over 33 seconds. Screen-off battery observations and the method for a with/without comparison are in the [battery notes](BATTERY.md).

## How it works

```text
Android (WinClipSync app + clipboard helper)  <-->  Windows (WinClipSync tray app)
          ^
          |  direct Android <--> Android link
          v
Android (WinClipSync app + clipboard helper)

Local Wi-Fi first · Bluetooth fallback · TLS 1.3 with pinned keys on every link
```

Android lets only the keyboard and the app on screen read the clipboard. WinClipSync therefore starts a small clipboard helper from your PC over USB, using Android's debugging bridge (ADB). Everything else, including the background service, receiving copies and screenshots, runs in the normal app.

## Install

**You need:** a Windows 11 PC, one or more Android 14+ phones or tablets, a USB data cable, and Google's free [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) on the PC. The cable is used once per device to pair, and again after the device restarts.

Previously used Uni, the old name of this app? Uninstall Uni on each Android device first, then follow these steps.

### 1. Set up the PC

1. Download `WinClipSync-<version>-preview-windows.zip` from [Releases](https://github.com/berlinflix/clipboard-sync-windows-android/releases/latest) and extract it to a permanent folder, such as `C:\Apps\WinClipSync`.
2. Download Platform-Tools for Windows and extract it so that `adb.exe` is at `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`. If the Android SDK is already installed elsewhere, set the `ANDROID_HOME` environment variable to that SDK folder instead.
3. **Set your home Wi-Fi to Private:** in **Settings → Network & internet → Wi-Fi**, select your network and choose **Private network**. WinClipSync's Wi-Fi sync works only on Private networks.
4. Run `WinClipSync.exe`. Its icon appears next to the clock; click **^** if you can't see it. If Windows Firewall asks, allow **Private networks** only.
5. Right-click the icon and tick **Start at Windows sign-in**.

### 2. Pair each Android device

1. Turn on USB debugging. Open **Settings → About phone** and tap **Build number** seven times. Then open **Developer options**, usually under **Settings → System**, and turn on **USB debugging**.
2. Install `WinClipSync-<version>-preview.apk` from the same release. Android may ask you to allow installs from your browser or file manager.
3. Open **WinClipSync** on the device and tap **Allow setup for 60 seconds**.
4. Connect the device to the PC by USB. When it asks **Allow USB debugging?**, tick **Always allow from this computer** and tap **Allow**.
5. On the PC, right-click the tray icon, choose **Pair USB device**, then **OK**.
6. On the device, tap **Enable background sync** and allow notifications and nearby devices (Bluetooth).
7. On the PC, choose **Restart Android clipboard helper** in the tray menu, then unplug the device.

Copy something: it's now on your other devices. Repeat these steps for each Android device.

### 3. Optional extras

- **Bluetooth fallback.** Pair each Android device with the PC in Windows **Settings → Bluetooth & devices** and confirm that the codes match.
- **Phone ↔ phone without the PC.** Once both Android devices are paired with the PC, tap **Allow setup for 60 seconds** on both, then choose **Pair Android devices** in the tray menu. No cable is needed: the PC introduces the two devices over the encrypted connections it already has with each. For the Bluetooth path, also pair the two devices with each other in their Bluetooth settings.
- **Automatic screenshots.** In the Android app, turn on **Automatic screenshots** and choose your **Screenshots** folder.

## After a device restarts

Android stops the clipboard helper when the device restarts or the system closes WinClipSync, and its notification then says **Clipboard setup required**. Unlock the device, plug it into the PC and choose **Restart Android clipboard helper** in the tray menu. Pairing is kept, and several paired devices can be plugged in at once.

## Troubleshooting

| What you see | What to do |
| --- | --- |
| **Connect a paired, authorized Android device over USB.** | Unlock the device and look for **Allow USB debugging?** on its screen. If no prompt appears, open **Developer options → Revoke USB debugging authorizations**, replug the cable and allow it. |
| **ADB not found.** | Check that `adb.exe` is at `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`, or set `ANDROID_HOME`. |
| **Installed WinClipSync does not match this trusted PC build.** | Install the APK from the same release as the Windows app. |
| **Open WinClipSync on Android and tap Enable background sync…** | Do that on the device, then choose **Restart Android clipboard helper** again. |
| A copy didn't reach a phone | WinClipSync writes to a device's clipboard only while it is awake and unlocked. Copy again after unlocking. |
| Images are slow | The devices are on Bluetooth, which manages about 20 KB/s. Connect them to the same Private Wi-Fi network. |
| **Shell pasted from your clipboard** on Android | That's the clipboard helper reading a new copy. It's expected. |
| OnePlus screenshots take about 5 seconds | OxygenOS releases a screenshot only when its preview closes. Turn the screenshot preview off to cut this to about half a second. |
| Bluetooth stopped connecting | Remove the device in both Windows and Android Bluetooth settings, then pair again. |

More detail, including uninstalling and security notes, is in the [setup guide](SETUP.md).

## Privacy

Only the copy itself leaves the device, and only to your paired devices, encrypted. The filters are best effort: unmarked secrets and private screenshots can still sync, so use **Pause** in the tray menu or the Android notification before copying private material. The Windows app is unsigned in this preview, so SmartScreen may warn; check downloads against `SHA256SUMS.txt` from the release. See [SECURITY.md](SECURITY.md) for the full data flow.

Tested on Windows 11, OnePlus Pad Go 2 (OxygenOS 16) and Nothing Phone (1) (Android 15).

## Build from source

Use PowerShell 7 in STA mode, the .NET Framework 4.8 that ships with Windows, Android SDK platform 36 and build-tools 36.0.0, and JDK 21. `ANDROID_HOME` and `JAVA_HOME` point the scripts at the SDK and JDK.

```powershell
pwsh -STA -File .\build.ps1
pwsh -STA -File .\test.ps1
```

The first build creates a local APK signing key under `.build/`, protected for your Windows account. Back it up: an APK signed with a different key cannot update an installed app. Keep `dist/WinClipSync.exe` and `dist/WinClipSync.exe.config` together with the matching `dist/WinClipSync.apk`, because the Windows app pins that exact APK. `test-android.ps1` runs device tests on your own development emulator.

Exit WinClipSync before running `./release.ps1`. It tests the build, verifies the APK signer and the APK digest embedded in the Windows app, and writes the release files and checksums to `dist/releases/`. Design notes and the test record are in [ECOSYSTEM_PLAN.md](ECOSYSTEM_PLAN.md) and [TESTING.md](TESTING.md).

## Contributing

Issues and pull requests are welcome, especially test reports from other Android devices and Windows setups. If WinClipSync saves you time, a star helps other people find it.

## License

[MIT](LICENSE)

The Android robot is reproduced or modified from work created and shared by Google and used according to terms described in the [Creative Commons 3.0 Attribution License](https://creativecommons.org/licenses/by/3.0/). Windows is a trademark of Microsoft and Android is a trademark of Google; WinClipSync is an independent project and is not affiliated with either company.
