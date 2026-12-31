# Validation

The hosted workflow runs the Windows and Java suite. Emulator and hardware checks run separately.

The native screenshot candidate is under validation. Earlier clipboard-only checks passed on 21 November; the 22 November Nothing test identified full-directory queries as a screenshot delay and timeout source. The replacement uses native file events and single-file queries.

| Check | What it verifies | How to run |
| --- | --- | --- |
| Build and protocol | Signed APK, text and image framing, Unicode, size and expiry limits, malformed frames, bounded peer-setup messages, Java-to-Windows TLS 1.3 and certificate pinning | `pwsh -STA -File ./test.ps1` |
| Windows | Protected trust storage, USB target and APK identity checks, setup result correlation, startup shortcut, native icon, privacy, ordering, authenticated reconnect and fanout, moving the latest copy from a dead Wi-Fi link to Bluetooth, cable-free phone pairing over the PC's encrypted links only with both setup windows open, and sockets kept from child processes | Same suite |
| Android emulator | Clipboard and exact PNGs both ways, stale-copy rejection, privacy flags, pause and resume, helper disconnect and recovery, Wi-Fi recovery, repeated Enable, and native screenshot/grant/privacy checks, including pending-file rename after a newer sensitive copy | `pwsh -STA -File ./test-android.ps1 -Serial emulator-5580 -Screenshots` |
| Screenshot boundaries | Exact persisted read-only grant and release, no old/outside/partial image replay, original source clipboard preserved, pause/sleep, native SystemUI capture, a publish more than five seconds after capture (OxygenOS), three switch off/on cycles, and reconnect only after display wake | Same emulator suite |
| Physical devices | Earlier builds passed text and images with Windows 11, OnePlus Pad Go 2 (Android 16), and Nothing Phone (1) (Android 14), including direct Android transfer with the PC stopped. Recheck the native-event build on both physical Androids and both transports. On 28 December, PC copies moved from a dead Wi-Fi link to Bluetooth on Nothing after 10 seconds, and only the newer of two quick copies arrived | [Setup](SETUP.md), [test record](ECOSYSTEM_PLAN.md) |
| Battery | Matched screen-off, unplugged intervals with WinClipSync enabled and force-stopped | [Battery measurement](BATTERY.md) |

Run the emulator command on your own test emulator, not on a device you use. It installs a synthetic clipboard fixture and changes the test emulator's radio and display state. The fixture stays outside release assets. Check actual text and image paste, with no duplicate or older copy replacing the newest item. Screenshot tests select the exact Screenshots folder and verify release of that grant; ordinary clipboard-only use needs no folder grant.

These checks establish the listed cases. A line-coverage percentage, other Android vendors and networks, and an independent security audit remain outside this evidence.
