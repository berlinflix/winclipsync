# WinClipSync setup guide

This guide covers every setup step, the optional extras, recovery and uninstalling. The [README](README.md#install) has the short version.

Use the same release on the PC and on every Android device: the Windows app accepts only the exact APK it was built with. Check the downloads against `SHA256SUMS.txt` from the release page. `VERIFY.txt` lists the APK signer's certificate fingerprint. The Windows executable is unsigned in this preview, so SmartScreen may warn.

**Requirements:** Windows 11, Android 14 or newer, a USB data cable, and Google's [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools).

> [!IMPORTANT]
> **Wi-Fi sync works only on networks that Windows marks as Private.** Set your home Wi-Fi to **Private network** in **Settings → Network & internet → Wi-Fi → your network**. On Public networks, WinClipSync uses the slower Bluetooth link instead.

## 1. Set up the PC

1. Extract `WinClipSync-<version>-preview-windows.zip` to a permanent folder, such as `C:\Apps\WinClipSync`. Keep `WinClipSync.exe` and `WinClipSync.exe.config` together.
2. Install Platform-Tools so that `adb.exe` is at `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`, or set `ANDROID_HOME` to an existing Android SDK folder. WinClipSync uses `adb` only over USB, for pairing and for starting the clipboard helper. If Windows Firewall asks about `adb.exe`, you can decline: USB doesn't need network access.
3. Run `WinClipSync.exe` as your normal Windows user. The tray icon appears next to the clock; click **^** if it's hidden.
4. Right-click the icon and tick **Start at Windows sign-in**. This adds a shortcut to your own [Startup folder](https://support.microsoft.com/en-us/windows/configure-startup-applications-in-windows-115a420a-0bff-4a6f-90e0-1934c844e473).

### Wi-Fi and the firewall

WinClipSync receives Wi-Fi connections from your paired devices on TCP port 42173. It works only on networks Windows treats as **Private**:

- Set your home Wi-Fi to Private in **Settings → Network & internet → Wi-Fi → your network**. Keep public, hotel and campus networks as Public; WinClipSync then uses Bluetooth there.
- If Windows Firewall asks when WinClipSync first starts, allow **Private networks** only.
- For a narrower rule that also limits connections to your local subnet, open PowerShell as administrator in the WinClipSync folder and run `.\allow-local-wifi.ps1`. It adds the rule only if it's missing and leaves existing rules alone, so remove any broader rule for WinClipSync in **Windows Defender Firewall → Advanced settings → Inbound Rules**.

## 2. Pair each Android device with the PC

Pair one device at a time.

1. **Turn on USB debugging.** Open **Settings → About phone** (on some devices **About device → Version**) and tap **Build number** seven times. Then open **Developer options**, usually under **Settings → System**, and turn on **USB debugging**. Leave **Wireless debugging** off.
2. **Install the app.** Copy `WinClipSync-<version>-preview.apk` to the device and open it, or run `adb -d install -r WinClipSync-<version>-preview.apk` on the PC from the download folder. Android may ask you to allow installs from your browser or file manager.
3. **Open WinClipSync** on the device and tap **Allow setup for 60 seconds**.
4. **Connect the USB cable.** When the device asks **Allow USB debugging?**, check that the key fingerprint belongs to your PC, tick **Always allow from this computer** and tap **Allow**. Authorize only a PC you trust: USB debugging gives that PC broad access to the device.
5. **On the PC,** right-click the tray icon, choose **Pair USB device**, then **OK**.
6. **On the device,** tap **Enable background sync**. Allow notifications so you can see the sync status, and nearby devices if you want Bluetooth.
7. **On the PC,** choose **Restart Android clipboard helper**. The device's WinClipSync notification should no longer say **Clipboard setup required**.
8. Unplug the cable and close the WinClipSync screen. Sync keeps running in the background.

Repeat for every Android device.

## 3. Optional: Bluetooth fallback

Bluetooth keeps your devices syncing when they aren't on the same Private Wi-Fi network. Pair each Android device with the PC in Windows **Settings → Bluetooth & devices → Add device**, and confirm that the codes match on both screens. Keep Bluetooth on at both ends. Text arrives in a second or two; images take longer, at about 20 KB/s.

## 4. Optional: sync two Android devices directly

With a direct link, your two Android devices exchange copies even when the PC is off. No cable is needed for this step.

1. Pair both devices with the PC first (section 2), and keep WinClipSync running on both. Both must be connected to the PC over Wi-Fi or Bluetooth.
2. Open WinClipSync on both devices and tap **Allow setup for 60 seconds** on each.
3. On the PC, choose **Pair Android devices** in the tray menu and confirm.
4. For the Bluetooth path, also pair the two devices with each other in their Bluetooth settings.

The PC introduces the two devices over the encrypted connections it already has with each: it gives each device the other's identity and a fresh shared key. A device accepts this only from the PC it is paired with, and only while its setup window is open.

## 5. Optional: automatic screenshots

Turn on **Automatic screenshots** in the Android app and select your device's **Screenshots** folder. Each new screenshot then goes to your other devices' clipboards. It is off by default.

- Android grants access to the whole selected folder, including subfolders. WinClipSync watches only that folder's new files, and reads them only while the device is unlocked. It never scans or re-sends old screenshots.
- Turning the switch off stops watching and releases the folder access.
- Screenshots carry no "sensitive" flag, so pause WinClipSync before capturing private screens.
- OxygenOS (OnePlus) releases a screenshot about five seconds after capture, when its preview closes. Turn the screenshot preview off for about half a second instead.

## Everyday use

- Copy and paste as usual. The Android notification shows the last transfer and its route, such as **Sent to PC over Wi-Fi**.
- A device accepts copies only while it is awake and unlocked. If you copied while it was locked, copy again after unlocking.
- **Pause** in the tray menu or the Android notification stops syncing until you resume. Use it before copying passwords or other private material: the filters catch marked and obvious secrets, but not everything.
- Android may show **Shell pasted from your clipboard**. That's the clipboard helper reading your new copy, and it's expected.
- Some keyboards, such as Gboard, show screenshots in their own clipboard panel without putting them on the system clipboard. Use automatic screenshots to sync those.

## After a device restarts

Android stops the clipboard helper whenever the device restarts or the system closes WinClipSync. The notification then says **Clipboard setup required**.

1. Unlock the device. If WinClipSync's notification is gone, open the app and tap **Enable background sync**.
2. Plug it into the PC. Tap **Allow** if it asks about USB debugging.
3. Choose **Restart Android clipboard helper** in the tray menu, then unplug.

Your pairing is kept. Several paired devices can be plugged in at once.

## Troubleshooting

- **Connect a paired, authorized Android device over USB.** The PC can't use the device yet. Unlock it and allow USB debugging. If no prompt appears, open **Developer options → Revoke USB debugging authorizations**, replug the cable and allow it again.
- **Installed WinClipSync does not match this trusted PC build.** Install the APK from the same release as the Windows app.
- **ADB not found.** Check the `adb.exe` location from section 1, or set `ANDROID_HOME`.
- **No Wi-Fi transfers.** Check that the network is Private on the PC and that both devices are on the same network. Transfers still work over Bluetooth.
- **Bluetooth stopped connecting.** Make sure each device lists the other in its saved Bluetooth devices. If not, remove the stale entry on both sides and pair again.
- **WinClipSync didn't start with Windows.** Check **Task Manager → Startup apps**. If you moved the folder, untick and tick **Start at Windows sign-in** again.
- **A secure connection was rejected.** Check that the device clocks are roughly correct and that every device runs the same release.

## Updating

Exit WinClipSync on the PC, replace its files with the new release, and start it again. Install the new APK over the old one on each device, then plug each device in and choose **Restart Android clipboard helper**. An APK update must be signed with the same key as the installed app.

**Coming from Uni 0.5**, the previous name of this app: uninstall Uni on each Android device, untick **Start at Windows sign-in** in Uni's tray menu and exit it, then set up WinClipSync from section 1. You can delete the old Uni folder and `%USERPROFILE%\.uniecosystem` afterwards.

## Uninstall

- **PC:** untick **Start at Windows sign-in**, choose **Forget all devices**, and **Exit**. Then delete the WinClipSync folder and `%USERPROFILE%\.winclipsync`. If you ran `allow-local-wifi.ps1`, remove its rule with `Remove-NetFirewallRule -Name WinClipSyncLocalWifi` in an administrator PowerShell.
- **Android:** uninstall WinClipSync, which removes its pairing data and any folder access. Revoke USB debugging authorizations if you no longer trust the PC.

See [SECURITY.md](SECURITY.md) for what data goes where and the known limits.
