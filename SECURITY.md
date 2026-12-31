# WinClipSync security policy

WinClipSync is a preview. Use **Security → Report a vulnerability** on GitHub when private reporting is enabled. Include the release, OS versions, generic status, and a synthetic reproduction. Keep clipboard contents, pairing commands, ADB keys, signing material, and private state out of reports.

## Where data goes

| Data | Access and destination |
| --- | --- |
| Clipboard text and referenced images | Read on the source. The latest eligible copy goes over local Wi-Fi or nearby Bluetooth to available paired devices. An unavailable route can hold the latest item in memory for up to two minutes |
| Saved screenshots | Optional read access to one selected local Screenshots tree. WinClipSync watches immediate-child events and reads new supported images only while active and unlocked. Turning off the switch releases the grant |
| Pairing and current image | Pairing stays in protected local state. The current received image stays in a private local cache for paste |

WinClipSync has no Internet relay, account, analytics, or clipboard database. Android's `INTERNET` permission enables the local TCP sockets. Discovery and Bluetooth addresses identify routes. TLS and enrolled keys decide which devices are trusted. Apps and OS features on a receiving device can handle pasted data under their own policies.

Windows uses an inbound TCP listener on port 42173. Limit access through the Windows firewall to trusted Private networks. The Windows ADB server used for USB setup should listen on localhost. [Firewall and USB setup](SETUP.md)

## Trust and limits

- WinClipSync reads the current system clipboard and its referenced image by default. It uses native Wi-Fi or Bluetooth. Every transfer uses TLS 1.3 with a pinned server certificate and a random 256-bit connecting-device secret. Android's own peer private key stays in Android Keystore. Direct Android peer trust uses a separate token from PC trust.
- Optional automatic screenshots require the setup-screen switch and an explicit read grant for one local Screenshots folder. Android grants the selected tree, including descendants. WinClipSync validates that path, observes immediate-child native events, queries only new screenshot metadata, and reads completed supported images while active and unlocked. No broad gallery permission is requested. Disabling stops the watcher and releases the persisted grant; pausing or locking stops observation.
- Saved screenshots have no clipboard sensitivity flags or reliable source-app attribution. Private image content cannot be classified reliably. Existing-file replay, partial files, stale copies, duplicate events, and newer sensitive-copy ordering must be tested before release.
- Enrollment with the PC requires an authorized physical USB connection and an explicit 60-second Android setup window. The PC checks the installed APK's full signed digest before enrollment or helper launch. The Android setup pipe is restricted to the ADB shell and accepts bounded data on stdin. Confirmation is correlated with a fresh request ID.
- Two Android devices already enrolled with the same PC are linked without a cable: the PC sends each device the other's identity and a fresh random 256-bit secret over the authenticated TLS session it already has with that device. A device answers only on its link to the PC it is paired with, and only while its own 60-second setup window is open. The PC already holds USB debugging trust for both devices, so this adds no new trust.
- Android stores pairing settings with Keystore-backed encryption. Windows uses current-user DPAPI and restricts its `%USERPROFILE%\.winclipsync` directory to the current user. Wi-Fi discovery and address hints are routing information. The cryptographic identity controls trust.
- Local filtering uses sensitivity flags, supported privacy markers, reliable password-source attribution, and obvious secret patterns. Unmarked sensitive text and images can still transfer. Use Pause before copying private material. Other clipboard apps can access published data according to OS rules.
- Size, type, dimensions, expiry, duplicates, and ordering are checked. Paused or locked destinations decline publication. A private current-image cache supports paste and can persist until replacement or cleanup. Pending-copy expiry does not erase files. Network observers can see timing, sizes, and endpoints.
- ADB grants broad debugging access. Keep authorization limited to your trusted PC and use physical USB for the helper. Android's background clipboard restriction remains separate from Bluetooth pairing. [Android clipboard service](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java)

Use matching APK and Windows assets from a trusted release. An APK update must keep the signer. The Windows preview lacks Authenticode signing. Checksums verify bytes when obtained through a trusted channel. Device and protocol tests cover their stated cases. This preview has had no independent security audit.
