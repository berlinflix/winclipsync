# Uni 0.5 preview setup

Use the same release on Windows 11 and each Android 14 or newer device. Verify the APK and ZIP against `SHA256SUMS.txt` obtained from the trusted release channel. `VERIFY.txt` records the public APK signer fingerprint and Windows signature status. The Windows executable is unsigned in this preview. Keep your normal security checks enabled.

## Pair each Android with the PC

1. Extract the Windows ZIP into a permanent folder. Keep `Uni.exe` and its `.config` together. Start Uni as your normal Windows user. **Start at Windows sign-in** in the tray menu manages Uni's per-user Startup shortcut. [Windows Startup apps](https://support.microsoft.com/en-us/windows/experience/startup-boot/configure-startup-applications-in-windows)
2. Install official Android SDK Platform-Tools. Uni looks under `ANDROID_HOME` or `%LOCALAPPDATA%\Android\Sdk\platform-tools`. [Platform-Tools](https://developer.android.com/tools/releases/platform-tools)
3. Enable USB debugging on Android and authorize your trusted PC. ADB authorization grants broad device debugging access. Use physical USB with wireless debugging off. Keep the Windows ADB server on localhost and decline inbound firewall access for `adb.exe` when using USB only. Connect one Android at a time for PC pairing; helper recovery restarts every paired Android connected over USB. [Android Debug Bridge](https://developer.android.com/tools/adb)
4. Install the matching `Uni-0.5-preview.apk` using Android's normal confirmation. Use `adb -d install -r .\Uni-0.5-preview.apk` from the download folder with your SDK's ADB executable.
5. In Android Uni, tap **Allow USB setup for 60 seconds**. Choose **Pair USB device** in the PC tray menu. Tap **Enable background sync** on Android and grant the normal notification and Bluetooth permissions you intend to use. Choose **Restart Android clipboard helper** on the PC.
6. Repeat for the other Android. Close the setup screen for normal background operation.

## Pair the two Android devices directly

Connect both already PC-paired Android devices by USB. In Uni on both devices, tap **Allow USB setup for 60 seconds**. Choose the PC tray action **Pair Android devices over USB** and confirm while both windows are open. Existing PC pairings stay saved. Keep background sync enabled on both Android devices, then unplug USB and use normal Copy and Paste. The two Android devices can exchange copies with the PC off.

Pair the devices you want to use over Bluetooth in their normal system Bluetooth settings and confirm matching codes. This includes the two Android devices for direct Bluetooth. Both radios must be on and in range. Bluetooth images can take longer.

For local Wi-Fi on a trusted home network, allow Uni's TCP port 42173 on the Windows Private profile only. A narrower rule can limit remote addresses to the local subnet. Check existing rules for Uni, since adding a narrower rule leaves earlier allowances in effect. Keep the hostel network Public and use Bluetooth if local Wi-Fi is unavailable. [Windows Firewall rules](https://learn.microsoft.com/en-us/windows/security/operating-system-security/network-security/windows-firewall/rules)

## Optional automatic screenshots

Turn on **Automatic screenshots** below the Android sync controls and select only the local **Screenshots** folder. It is off by default. Android grants read access to the selected tree, including descendants; Uni watches only immediate-child events and reads newly saved supported images while active and unlocked. Turning the switch off stops the watcher and releases the saved grant.

Use normal screenshot buttons or gestures. Native file events trigger a lookup of just the new screenshot and the existing encrypted image transfer; old files are not replayed. Android lets only the screenshot app read a screenshot until it is published. OxygenOS publishes when its screenshot preview closes, about five seconds after capture; with the preview turned off, it publishes in about half a second. The source clipboard is preserved. Screenshots have no clipboard sensitivity flags or reliable originating-app attribution, so pause before taking private screenshots.

## Daily use and recovery

- Close the Android setup screen and leave its background service enabled. Make a fresh copy after unlocking or resuming a destination. Use Pause before copying sensitive material. Unmarked secrets and private images can pass the filters.
- Pause stays on until you tap **Resume** in the notification or **Enable background sync** in Uni. While the helper is running, resuming works without USB.
- Uni's notification names the last transfer's destination or source and its transport, such as **Sent to PC over Wi-Fi** or **Received from Android over Bluetooth**. Wi-Fi recovery reacts to the local address becoming ready. After a PC address change, a paired Bluetooth connection can supply its new local address.
- **Clipboard setup required** after reboot or process termination means start the helper again over trusted USB. Unlock Android first, enable background sync if its service is stopped, connect it (one or both paired devices), choose **Restart Android clipboard helper**, then unplug. The app verifies the full installed APK hash before starting the helper.
- Android may show **Shell pasted from your clipboard** when the USB-started helper reads a fresh local copy for sync. This read notice alone does not indicate an echo loop. Uni skips its marked incoming copies before reading their contents.
- Clipboard screenshots sync when their actual image reaches the system clipboard. On the tested Nothing Phone (1), Gboard displayed a screenshot while the system clipboard retained its old text. Use the optional screenshot switch for automatic transfer on that setup. Without it, Uni syncs only actual clipboard copies.
- Keep device clocks reasonably correct. If Uni reports a secure connection rejection, check the saved pairing and use matching builds. Install APK updates with the same signer, exit the Windows client before replacing its files, and recover the helper afterward.
- For Bluetooth fallback, check that each device appears in the other's saved Bluetooth devices. The Windows Quick Settings tile reports live Bluetooth activity. If one side has lost the bond and pairing fails, remove the stale entry in system Bluetooth settings, then pair again and confirm matching codes. Uni's USB enrollment is separate. [Windows Bluetooth troubleshooting](https://support.microsoft.com/en-gb/windows/hardware/bluetooth/troubleshoot-bluetooth-not-connecting-in-windows)
- Windows starts Uni at sign-in when enabled. If it is absent, check Uni in Task Manager → Startup apps and verify its shortcut target. If the executable moves, recreate its startup shortcut from the new location.

Turn off **Start at Windows sign-in** before removing the Windows app. **Forget all devices** revokes PC trust. Clear Uni's data or uninstall it on Android to remove that device's saved peer trust, and revoke USB debugging authorization for an untrusted PC. Keep `%USERPROFILE%\.uniecosystem` private. Received image cache files may remain until replacement or cleanup. [Security limits](SECURITY.md)
