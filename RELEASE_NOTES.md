# Changelog

## 0.6 preview

**Uni is now WinClipSync**, with a new logo. The Android package is now `com.winclipsync` and the APK has a new signing key, so this version installs as a new app: uninstall Uni on each Android device, then pair again over USB. The Windows app keeps its state in `%USERPROFILE%\.winclipsync`. See [Updating](SETUP.md#updating).

- **Link two phones without a cable.** Once both phones are paired with the PC, tap **Allow setup** on each and choose **Pair Android devices** in the tray. The PC introduces them over the encrypted connections it already has, so the second USB cable is no longer needed. The **Allow USB setup** button is now **Allow setup**.
- **Copies reach a phone that silently left Wi-Fi.** The PC now stops waiting after 10 seconds without an acknowledgement and resends the copy over Bluetooth. Before, the copy was lost and the dead link could hold up later copies for up to two minutes. On a Nothing Phone (1) with Wi-Fi switched off, a PC copy arrived 10.3 seconds after it was made and the next one in 0.1 seconds.
- **The newest copy wins.** If several copies were waiting on that dead link, only the newest is resent.
- **Wi-Fi works right after a restart.** The `adb` process that the PC app starts for USB setup no longer inherits the app's network sockets, which had blocked a restarted app from accepting Wi-Fi connections.
- **One click restarts every helper.** **Restart Android clipboard helper** now restarts every paired Android device connected over USB.
- **OnePlus screenshots sync.** Screenshots are no longer dropped when OxygenOS publishes them about five seconds after capture, when its preview closes.
- **Setup screen fits Android 15 and later.** Its content now stays clear of the status and navigation bars, which Android draws over apps edge to edge.
- **Easier firewall setup.** `allow-local-wifi.ps1` ships in the Windows ZIP and works from the release folder.
- New README and setup guide, with step-by-step instructions and troubleshooting.

## 0.5 preview (released as Uni)

The first public release.

- Clipboard sync for text, links and images between Windows 11 and Android 14+, and directly between two Android devices with the PC off.
- Optional automatic screenshots from one selected Screenshots folder, using native file events.
- Local Wi-Fi first, Bluetooth fallback, and TLS 1.3 with pinned device identities on every link.
- Privacy filters for sensitivity-marked copies, password managers and obvious secrets.
- Pause, lock and stale-copy protection. Copied PNG and JPEG bytes arrive unchanged.

## Known limits

- The Windows app is not code-signed, so SmartScreen may warn. Check downloads against `SHA256SUMS.txt`.
- Android requires the clipboard helper to be restarted over USB after each device restart.
- Bluetooth image transfers are slow, at about 20 KB/s. Wi-Fi is fast.
- The matched battery comparison is still pending; see [BATTERY.md](BATTERY.md).
- There has been no independent security audit; see [SECURITY.md](SECURITY.md).
