using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.RegularExpressions;

namespace WinClipSync {
    public static partial class Usb {
        static string AdbPath() {
            string sdk = Environment.GetEnvironmentVariable("ANDROID_HOME");
            if (String.IsNullOrEmpty(sdk)) sdk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Android", "Sdk");
            string path = Path.Combine(sdk, "platform-tools", "adb.exe");
            if (!File.Exists(path)) throw new FileNotFoundException("ADB not found. Install Android SDK platform-tools or set ANDROID_HOME.");
            return path;
        }

        public static string Run(string arguments, string input = null, int timeout = 20000) {
            var info = new ProcessStartInfo(AdbPath(), arguments) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true, RedirectStandardInput = true };
            using (var process = Process.Start(info)) {
                var output = process.StandardOutput.ReadToEndAsync();
                var errors = process.StandardError.ReadToEndAsync();
                if (input != null) process.StandardInput.Write(input);
                process.StandardInput.Close();
                if (!process.WaitForExit(timeout)) { process.Kill(); throw new IOException("ADB timed out. Unlock Android and check the USB authorization prompt."); }
                if (process.ExitCode != 0) throw new IOException("USB command failed. Check the cable, authorization, and installed WinClipSync app.");
                return output.Result;
            }
        }

        public static string SelectSerial() {
            string serial = Run("-d get-serialno").Trim();
            if (!Regex.IsMatch(serial, @"\A[-A-Za-z0-9._]+\z") || serial == "unknown" || serial.StartsWith("emulator-"))
                throw new IOException("Connect exactly one authorized Android device over USB for setup.");
            return serial;
        }

        internal static void VerifyDigest(string output) {
            Match digest = Regex.Match(output.Trim(), @"\A([a-fA-F0-9]{64})[ \t]+/[A-Za-z0-9/._=+~\-]+\.apk\z");
            if (!digest.Success || !String.Equals(digest.Groups[1].Value, ApkIdentity.Sha256, StringComparison.OrdinalIgnoreCase))
                throw new IOException("Installed WinClipSync does not match this trusted PC build. Install WinClipSync.apk from the same build before USB setup.");
        }

        static string VerifiedApk(string prefix) {
            string apk = Run(prefix + "pm path com.winclipsync").Trim();
            if (!Regex.IsMatch(apk, @"\Apackage:/[A-Za-z0-9/._=+~\-]+\.apk\z")) throw new IOException("WinClipSync is not installed or its package path is unsupported.");
            apk = apk.Substring(8);
            VerifyDigest(Run(prefix + "sha256sum " + apk));
            return apk;
        }

        public static string[] LocalAddresses() {
            var addresses = new List<string>();
            foreach (NetworkInterface adapter in NetworkInterface.GetAllNetworkInterfaces()) {
                if (adapter.OperationalStatus != OperationalStatus.Up || adapter.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                if (adapter.GetIPProperties().GatewayAddresses.Count == 0) continue;
                foreach (UnicastIPAddressInformation address in adapter.GetIPProperties().UnicastAddresses) {
                    if (address.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(address.Address)) addresses.Add(address.Address.ToString());
                }
            }
            return addresses.Distinct().Take(4).ToArray();
        }

        static string BluetoothAddress(string prefix) {
            string mac = Run(prefix + "settings get secure bluetooth_address").Trim();
            if (!Regex.IsMatch(mac, @"\A(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\z") || mac.StartsWith("02:00:00")) {
                Match match = Regex.Match(Run(prefix + "dumpsys bluetooth_manager"), @"(?:address|mAddress)\s*[:=]\s*((?:[0-9A-F]{2}:){5}[0-9A-F]{2})", RegexOptions.IgnoreCase);
                mac = match.Success ? match.Groups[1].Value : "";
            }
            return Regex.IsMatch(mac, @"\A(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\z") && !mac.StartsWith("02:00:00") ? mac : "";
        }

        public static Device Pair(State state) {
            string serial = SelectSerial();
            string prefix = "-s " + serial + " shell ";
            VerifiedApk(prefix);
            string[] addresses = LocalAddresses();
            if (addresses.Length == 0) throw new IOException("Connect the PC to a network before pairing.");
            string mac = BluetoothAddress(prefix);
            var device = new Device { Id = Guid.NewGuid().ToString("N"), Secret = Convert.ToBase64String(State.Random(32)), Serial = serial, Bluetooth = mac };
            var config = new Dictionary<string, object> {
                { "id", device.Id }, { "secret", device.Secret }, { "pin", state.Pin }, { "hosts", String.Join(",", addresses) }
            };
            WriteSetup(prefix, "pc-setup", config, null);
            state.Add(device);
            return device;
        }

        public static void StartHelper(State state) {
            PeerTarget[] targets = SelectUsbTargets(Run("devices -l"), PresentUsbIds(), state.Devices().Select(value => value.Serial));
            if (targets.Length == 0) throw new IOException("Connect a paired, authorized Android device over USB.");
            IOException failure = null;
            foreach (PeerTarget target in targets) {
                try { StartHelper(target.Prefix); } catch (IOException error) { if (failure == null) failure = error; }
            }
            if (failure != null) throw failure;
        }

        static void StartHelper(string prefix) {
            string apk = VerifiedApk(prefix);
            Match uid = Regex.Match(Run(prefix + "cmd package list packages -U com.winclipsync"), @"package:com\.winclipsync\s+uid:(\d+)\b");
            if (!uid.Success) throw new IOException("Could not verify Android app identity.");
            string status = Run(prefix + "content call --uri content://com.winclipsync.bridge --method status");
            if (!Regex.IsMatch(status, @"\bactive=true\b")) throw new IOException("Open WinClipSync on Android and tap Enable background sync before starting clipboard access.");
            string processIds = Run(prefix + "\"pidof clipsync.helper || true\"").Trim();
            if (Regex.IsMatch(processIds, @"\A\d+(?: \d+)*\z")) Run(prefix + "kill " + processIds);
            Run(prefix + "\"CLASSPATH='" + apk + "' nohup app_process / --nice-name=clipsync.helper com.winclipsync.ClipboardBridge " + uid.Groups[1].Value + " >/dev/null 2>&1 </dev/null &\"");
        }
    }
}
