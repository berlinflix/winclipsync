# Battery measurement

The matched unplugged comparison is pending. APK size, a short CPU sample, and emulator sleep tests measure different things from battery drain.

WinClipSync waits for clipboard, optional native screenshot-file, and network events. Android cancels outbound reconnect and discovery on display sleep. Established links can remain available without an app heartbeat. Incoming images are declined before decoding or writing when the Android device is asleep or locked. Optional screenshot observation stops when the display sleeps. It uses native file events without idle directory scans.

## Enabled observations

On 7 November 2026, both devices stayed unplugged, unused, and screen off with WinClipSync enabled. The laptop was shut down. Times are local.

| Device | Start | End | Elapsed | Whole-device drop |
| --- | --- | --- | --- | --- |
| OnePlus Pad Go 2 | 3:27 AM at 92% | 9:00 PM at 87% | 17 h 33 min | 5 percentage points |
| Nothing Phone (1) | 5:30 AM at 53% | 1:42 PM at 45% | 8 h 12 min | 8 percentage points |

These are whole-device changes under the recorded conditions on the earlier screenshot preview, before the native-event screenshot watcher replaced directory queries. They do not measure the current clipboard-only build. A stopped-app run under comparable conditions is needed before estimating that preview's additional drain; a current-build comparison needs new matched runs.

## Short runtime sample

The retired screenshot candidate's signed APK was 66,083 bytes. A single USB-connected sample measured process CPU and memory with both Android displays awake at the two readings. Activity between readings was uncontrolled. These are historical samples, not results for the current build.

| Device | CPU time over the sample | Memory at the end |
| --- | --- | --- |
| OnePlus Pad Go 2 | App 20 ms, helper below the counter's 10 ms resolution, over about 31 seconds | 50.0 MiB app and 60.8 MiB helper, proportional set size |
| Nothing Phone (1) | App 10 ms, helper below the counter's 10 ms resolution, over about 31 seconds | 30.1 MiB app and 44.2 MiB helper, proportional set size |
| Windows 11 | 15.62 ms over 33.07 seconds | 75.5 MiB working set and 50.9 MiB private memory |

The Android memory figures allocate a share of shared pages to each process. These observations do not measure battery drain.

## Method

On each device, record the battery percentage and local time before locking and again before reconnecting USB. Match the enabled and stopped runs on that device. Use similar starting charge and temperature, the same Wi-Fi and Bluetooth settings, and the same PC state. For these observations, repeat with the laptop shut down for 17 h 33 min on OnePlus and 8 h 12 min on Nothing.

1. Leave the same WinClipSync build enabled for the active interval. Record its APK hash and record whether optional automatic screenshots are enabled for current-build measurements.
2. Force-stop WinClipSync and verify its clipboard helper has stopped for the baseline interval.
3. Leave both Androids unused and uncharged. Note any interruption, change in radios, or OS update. Repeat an interrupted or mismatched interval.

The comparison reports each device's raw start and end levels, actual elapsed time, and percentage-point drop. It also shows the equivalent rate per eight hours when intervals differ slightly. Phone percentages are rounded, and one pair of runs is a practical check rather than a general battery claim.

After collecting both intervals, record anonymized results in a CSV with the header `device,condition,start_pct,end_pct,hours,pc_state`. Use `stopped` and `enabled` once per device, with `off` for the laptop state in this comparison. The plot checks for runs of at least 7.5 hours, starting charge within five percentage points, matching PC state, and durations within 30 minutes on each device. Compare the other conditions manually. The eight-hour rates scale the observed whole-device drops to a common duration.

With Python and Matplotlib installed, run `python tools/plot-battery.py readings.csv battery-drain.svg`. Publish the CSV alongside the SVG. The plotting tool is only for the release report.
