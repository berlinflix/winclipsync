using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Management;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;

namespace WinClipSync {
    public static partial class Usb {
        internal sealed class PeerTarget {
            public string Serial;
            public ulong Transport;
            public string Prefix { get { return "-t " + Transport.ToString(CultureInfo.InvariantCulture) + " shell "; } }
        }

        static bool PeerSerial(string serial) {
            return serial != null && Regex.IsMatch(serial, @"\A[-A-Za-z0-9._]+\z")
                && !serial.Equals("unknown", StringComparison.OrdinalIgnoreCase) && !serial.StartsWith("emulator-", StringComparison.OrdinalIgnoreCase)
                && serial.IndexOf("_adb-tls-", StringComparison.OrdinalIgnoreCase) < 0;
        }

        internal static PeerTarget[] SelectUsbTargets(string adbDevices, IEnumerable<string> presentUsbIds, IEnumerable<string> trustedSerials) {
            if (adbDevices == null || adbDevices.Length > 32768 || presentUsbIds == null || trustedSerials == null) throw new IOException("USB device inventory is unavailable.");
            var known = new HashSet<string>(StringComparer.Ordinal);
            foreach (string serial in trustedSerials) if (!PeerSerial(serial) || !known.Add(serial)) throw new IOException("Stored USB device identities are invalid or ambiguous.");
            string[] physical = presentUsbIds.Where(value => value != null && value.StartsWith("USB\\", StringComparison.OrdinalIgnoreCase)).ToArray();
            var selected = new Dictionary<string, PeerTarget>(StringComparer.Ordinal);
            var transports = new HashSet<ulong>();
            foreach (string line in adbDevices.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)) {
                Match row = Regex.Match(line.Trim(), @"\A(\S+)\s+device(?:\s|$)");
                if (!row.Success) continue;
                string serial = row.Groups[1].Value;
                if (!PeerSerial(serial) || !physical.Any(value => value.EndsWith("\\" + serial, StringComparison.OrdinalIgnoreCase))) continue;
                if (!known.Contains(serial)) throw new IOException("Pair each connected Android device with this PC first.");
                MatchCollection ids = Regex.Matches(line, @"(?:^|\s)transport_id:([0-9]+)(?=\s|$)");
                ulong transport;
                if (selected.ContainsKey(serial) || ids.Count != 1 || !UInt64.TryParse(ids[0].Groups[1].Value, NumberStyles.None, CultureInfo.InvariantCulture, out transport)
                        || transport == 0 || !transports.Add(transport)) throw new IOException("USB device transports are ambiguous.");
                selected.Add(serial, new PeerTarget { Serial = serial, Transport = transport });
            }
            return selected.Values.OrderBy(value => value.Serial, StringComparer.Ordinal).ToArray();
        }

        static string[] PresentUsbIds() {
            var ids = new List<string>();
            try {
                using (var query = new ManagementObjectSearcher("SELECT PNPDeviceID FROM Win32_PnPEntity WHERE Present = True AND PNPDeviceID LIKE 'USB%'")) {
                    query.Options.Timeout = TimeSpan.FromSeconds(5);
                    using (ManagementObjectCollection devices = query.Get())
                        foreach (ManagementBaseObject device in devices) using (device) { string id = device["PNPDeviceID"] as string; if (id != null) ids.Add(id); }
                }
            } catch (ManagementException) { throw new IOException("Windows could not verify physical USB device presence."); }
            return ids.ToArray();
        }

        internal static void ValidatePeerHosts(string hosts) {
            if (hosts == null || hosts.Length > 63) throw new IOException("Invalid Android address hints.");
            string[] values = hosts.Length == 0 ? new string[0] : hosts.Split(',');
            if (values.Length > 4 || values.Distinct(StringComparer.Ordinal).Count() != values.Length) throw new IOException("Invalid Android address hints.");
            foreach (string value in values) {
                IPAddress address;
                if (!IPAddress.TryParse(value, out address) || address.AddressFamily != AddressFamily.InterNetwork || address.ToString() != value)
                    throw new IOException("Invalid Android address hints.");
                byte first = address.GetAddressBytes()[0];
                if (first == 0 || first == 127 || first >= 224) throw new IOException("Invalid Android address hints.");
            }
        }

        internal static int ParseSetupResult(string output, string request) {
            if (output == null || output.Length > 512 || request == null || !Regex.IsMatch(request, @"\A[a-f0-9]{32}\z")) throw new IOException("Invalid USB setup result.");
            Match result = Regex.Match(output.Trim(), @"\AResult:\s*Bundle\[\{(?:request=(?<request>[a-f0-9]{32}),\s*result=(?<result>-1|0|1)|result=(?<result>-1|0|1),\s*request=(?<request>[a-f0-9]{32}))\}\]\z");
            if (!result.Success || result.Groups["request"].Value != request) throw new IOException("USB setup result did not match its request.");
            return Int32.Parse(result.Groups["result"].Value, CultureInfo.InvariantCulture);
        }

        static void WriteSetup(string prefix, string path, Dictionary<string, object> config, Dictionary<string, object> transport) {
            if (path != "pc-setup") throw new IOException("Invalid USB setup operation.");
            string request = Guid.NewGuid().ToString("N");
            var envelope = new Dictionary<string, object> { { "request", request }, { "config", config } };
            if (transport != null) foreach (var item in transport) envelope.Add(item.Key, item.Value);
            string body = new JavaScriptSerializer().Serialize(envelope);
            if (Encoding.UTF8.GetByteCount(body) > 4096) throw new IOException("USB setup data is too large.");
            Run(prefix + "-T content write --uri content://com.winclipsync.bridge/" + path, body, 10000);
            var elapsed = Stopwatch.StartNew();
            while (elapsed.ElapsedMilliseconds < 5000) {
                int timeout = (int)Math.Min(2000, 5000 - elapsed.ElapsedMilliseconds);
                if (timeout <= 0) break;
                string result = Run(prefix + "content call --uri content://com.winclipsync.bridge --method setupResult --arg " + request, null, timeout);
                int code = ParseSetupResult(result, request);
                if (code == 1) return;
                if (code == 0) throw new IOException("USB setup was rejected. Tap Allow setup on the Android device and retry within 60 seconds.");
                Thread.Sleep(100);
            }
            throw new IOException("USB setup completion could not be confirmed. Check WinClipSync before retrying.");
        }
    }
}
