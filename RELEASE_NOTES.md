# Uni 0.5 preview

The current candidate restores the optional **Automatic screenshots** switch below the Android sync controls. Enabling requests read access to one selected local Screenshots folder; disabling stops observation and releases it. Clipboard-only mode remains the default. Normal screenshot gestures can send new supported images through the same authenticated encrypted links.

The screenshot delay audit on Nothing found directory queries taking 1.9–5.6 seconds, sometimes exhausting the preparation deadline. The replacement uses native FileObserver/inotify events and queries only the new screenshot. In a single diagnostic run, that query took 17 ms, reading took 36 ms, and image preparation finished 269 ms after the first file event. Bluetooth transfer plus PC acknowledgement took a further 8,863 ms for the 133,996-byte PNG. The user pasted the image in Paint. These measurements are specific to that run. Timing diagnostics are excluded from release source.

OxygenOS publishes a screenshot only when its preview closes, about 5.2 seconds after capture, and Android lets only the screenshot app read it before then. A deadline counted from capture therefore dropped tablet screenshots; it now starts at publication. With the preview off, OxygenOS publishes in about half a second. **Restart Android clipboard helper** now restarts every paired Android connected over USB. The release build passed the Windows/Java suite and the owned emulator suite, including a publish more than five seconds after capture and three switch off/on cycles. Over Nothing's hotspot, a Nothing screenshot reached the tablet about 1 second after capture, and a tablet screenshot reached Nothing about 4.8 seconds after capture with the preview on. A Nothing screenshot reached the PC over Bluetooth in 8.1 seconds. Each figure comes from a single run.

Gboard can display a screenshot without updating Android's system clipboard, as verified on Nothing. Automatic screenshot mode therefore requires the selected-folder grant. Saved screenshots lack clipboard sensitivity flags and reliable originating-app attribution; pause before capturing private material.

The helper checks incoming-copy metadata before reading clipboard contents. Helper disconnects update the notification, and an old helper cannot clear a replacement's connection state. Ordinary local reads can still trigger Android's Shell clipboard-access notice.

The Wi-Fi recovery checks passed on the OnePlus Pad Go 2 and the owned emulator. The mixed Wi-Fi and Bluetooth handoff also passed on the OnePlus and Nothing Phone (1).

This candidate adds a direct Android link that can run with the PC off. Copies go independently to the PC and the other Android when available. Wi-Fi is preferred with Bluetooth fallback. The previous Internet relay, its runtime configuration, and its deployment tools were removed.

The PC and Android setup tools use a protected USB stdin pipe. Both existing PC pairings were preserved when correcting the split Windows identity store. The shared logo is embedded in Windows and Android, and Windows startup uses a per-user Startup shortcut.

The native and Java suite covers the protocol, wrong credentials, privacy, expiry, PC fanout, startup, icon identity, and USB setup validation. On the OnePlus Pad Go 2 and Nothing Phone (1), synthetic text and byte-exact PNGs passed in all directions with Windows, first on home Wi-Fi and then over Bluetooth with both Android Wi-Fi radios off. Both Android devices also exchanged text and PNGs directly on each transport with the Windows client stopped. Sensitivity-marked Android copies stayed local.

The current APK also passed emulator checks for bidirectional text and PNGs, stale-copy rejection, sensitivity flags, pause without replay, and repeated Enable notification recovery. Native Android TLS tests rejected incorrect pins and tokens and preserved image bytes and expiry.

Ordinary image copying passed with both Android USB cables unplugged and Uni's screens closed. An image copied on Nothing reached both OnePlus and Windows, and an image copied on OnePlus reached both Nothing and Windows. Bluetooth images took longer. Windows sign-in launch passed after a real restart on 0.5. Prior OnePlus acceptance covered pause and locks, short sleep, and reboot with USB recovery. Longer unplugged battery testing remains pending.

Windows now checks the enrolled address against its authenticated Classic Bluetooth devices before opening an RFCOMM socket. If the system refuses authentication, repair the system pairing and restart Uni. This check uses the bond saved on Windows. A stale bond can still require system re-pairing.

When an authenticated Bluetooth session drops, Windows retries after two seconds and backs off to one minute if the peer stays unavailable. The OnePlus kept its bond through a tablet Bluetooth radio cycle and a Windows restart. Ordinary text copied both ways with tablet Wi-Fi off. Android direct links now retire a Wi-Fi socket when its peer withdraws the remote address over authenticated Bluetooth, and use bounded backoff when reconnecting to a bonded peer.

With Nothing Wi-Fi left on, fresh text copied promptly in both Android directions immediately after switching only the OnePlus Wi-Fi off. The original system Bluetooth bond loss remains unexplained. These checks establish recovery after the clean system re-pair.

The Wi-Fi recovery audit adds passive link-property notifications, destination-specific network binding, and an immediate Wi-Fi retry after Bluetooth reconnects. An Android peer keeps a retry request that arrives during another attempt. Notifications now identify the actual transport used for each completed transfer. The production app contains no Wi-Fi radio toggle. The system-reported Wi-Fi-off state in the later speed check remains unexplained.

Windows replaces an older connection after the same device authenticates on the same transport. A regression test failed against the old code and passed with this change. The emulator passed Wi-Fi loss and reconnection followed by clipboard and privacy checks. On the physical OnePlus, the Android Wi-Fi link returned about three seconds after the radio came back on. Both Android image directions were quick and reported Wi-Fi.

The earlier clipboard-only APK was 57,888 bytes. The Windows executable is 83,968 bytes plus its 163-byte configuration. Keep the [MIT license](LICENSE) with redistributed binaries. The temporary development fixture stays outside the packaged assets.

Use `./release.ps1` with Uni exited to run checks and generate the allowlisted package. Verify the signing identity and checksums before sharing. This is a local preview candidate. [Setup](SETUP.md) · [Security](SECURITY.md)
