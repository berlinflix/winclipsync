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

namespace Uni {
    public static partial class Usb {
        internal sealed class PeerTarget {
            public string Serial;
            public ulong Transport;
            public string Prefix { get { return "-t " + Transport.ToString(CultureInfo.InvariantCulture) + " shell "; } }
        }

        internal sealed class AndroidIdentity {
            public string Id;
            public string Pin;
            public string Hosts;
        }

        static bool PeerSerial(string serial) {
            return serial != null && Regex.IsMatch(serial, @"\A[-A-Za-z0-9._]+\z")
                && !serial.Equals("unknown", StringComparison.OrdinalIgnoreCase) && !serial.StartsWith("emulator-", StringComparison.OrdinalIgnoreCase)
                && serial.IndexOf("_adb-tls-", StringComparison.OrdinalIgnoreCase) < 0;
        }

        internal static PeerTarget[] SelectPeerTargets(string adbDevices, IEnumerable<string> presentUsbIds, IEnumerable<string> trustedSerials) {
            PeerTarget[] targets = SelectUsbTargets(adbDevices, presentUsbIds, trustedSerials);
            if (targets.Length != 2) throw new IOException("Connect exactly two already paired, authorized Android devices over physical USB.");
            return targets;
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

        static string IdentityField(Dictionary<string, object> identity, string name) {
            object value;
            if (!identity.TryGetValue(name, out value) || !(value is string)) throw new IOException("Invalid Android peer identity.");
            return (string)value;
        }

        internal static AndroidIdentity ParsePeerIdentity(string output, string pcId, string pcPin) {
            if (output == null || output.Length > 8192) throw new IOException("Invalid Android peer identity.");
            Match match = Regex.Match(output.Trim(), @"\AResult:\s*Bundle\[\{identity=([A-Za-z0-9+/]+={0,2})\}\]\z");
            if (!match.Success) throw new IOException("Open Uni on both Android devices and allow USB setup for 60 seconds.");
            Dictionary<string, object> values;
            try {
                byte[] encoded = Convert.FromBase64String(match.Groups[1].Value);
                if (encoded.Length > 4096) throw new IOException("Invalid Android peer identity.");
                values = new JavaScriptSerializer { MaxJsonLength = 4096, RecursionLimit = 8 }.Deserialize<Dictionary<string, object>>(new UTF8Encoding(false, true).GetString(encoded));
            } catch (FormatException) { throw new IOException("Invalid Android peer identity."); }
            catch (ArgumentException) { throw new IOException("Invalid Android peer identity."); }
            catch (InvalidOperationException) { throw new IOException("Invalid Android peer identity."); }
            if (values == null || values.Count != 5) throw new IOException("Invalid Android peer identity.");
            var identity = new AndroidIdentity { Id = IdentityField(values, "id"), Pin = IdentityField(values, "pin"), Hosts = IdentityField(values, "hosts") };
            if (!Regex.IsMatch(identity.Pin, @"\A[a-f0-9]{64}\z") || identity.Id != identity.Pin.Substring(0, 32)
                    || IdentityField(values, "pcId") != pcId || !String.Equals(IdentityField(values, "pcPin"), pcPin, StringComparison.OrdinalIgnoreCase))
                throw new IOException("Android must already be paired with this PC before direct peer setup.");
            ValidatePeerHosts(identity.Hosts);
            return identity;
        }

        internal static int ParseSetupResult(string output, string request) {
            if (output == null || output.Length > 512 || request == null || !Regex.IsMatch(request, @"\A[a-f0-9]{32}\z")) throw new IOException("Invalid USB setup result.");
            Match result = Regex.Match(output.Trim(), @"\AResult:\s*Bundle\[\{(?:request=(?<request>[a-f0-9]{32}),\s*result=(?<result>-1|0|1)|result=(?<result>-1|0|1),\s*request=(?<request>[a-f0-9]{32}))\}\]\z");
            if (!result.Success || result.Groups["request"].Value != request) throw new IOException("USB setup result did not match its request.");
            return Int32.Parse(result.Groups["result"].Value, CultureInfo.InvariantCulture);
        }

        static void WriteSetup(string prefix, string path, Dictionary<string, object> config, Dictionary<string, object> transport) {
            if (path != "pc-setup" && path != "peer-setup") throw new IOException("Invalid USB setup operation.");
            string request = Guid.NewGuid().ToString("N");
            var envelope = new Dictionary<string, object> { { "request", request }, { "config", config } };
            if (transport != null) foreach (var item in transport) envelope.Add(item.Key, item.Value);
            string body = new JavaScriptSerializer().Serialize(envelope);
            if (Encoding.UTF8.GetByteCount(body) > 4096) throw new IOException("USB setup data is too large.");
            Run(prefix + "-T content write --uri content://com.uniecosystem.bridge/" + path, body, 10000);
            var elapsed = Stopwatch.StartNew();
            while (elapsed.ElapsedMilliseconds < 5000) {
                int timeout = (int)Math.Min(2000, 5000 - elapsed.ElapsedMilliseconds);
                if (timeout <= 0) break;
                string result = Run(prefix + "content call --uri content://com.uniecosystem.bridge --method setupResult --arg " + request, null, timeout);
                int code = ParseSetupResult(result, request);
                if (code == 1) return;
                if (code == 0) throw new IOException("USB setup was rejected. Allow USB setup on both Android devices and retry within 60 seconds.");
                Thread.Sleep(100);
            }
            throw new IOException("USB setup completion could not be confirmed. Check Uni before retrying.");
        }

        public static void PairAndroidPeers(State state) {
            Device[] known = state.Devices();
            PeerTarget[] targets = SelectPeerTargets(Run("devices -l"), PresentUsbIds(), known.Select(value => value.Serial));
            foreach (PeerTarget target in targets) VerifiedApk(target.Prefix);
            AndroidIdentity[] identities = targets.Select(target => ParsePeerIdentity(Run(target.Prefix + "content call --uri content://com.uniecosystem.bridge --method peerIdentity"), known.Single(value => value.Serial == target.Serial).Id, state.Pin)).ToArray();
            if (identities[0].Id == identities[1].Id || identities[0].Pin == identities[1].Pin) throw new IOException("Two distinct Android identities are required.");
            string[] bluetooth = targets.Select(target => BluetoothAddress(target.Prefix)).ToArray();
            for (int index = 0; index < 2; index++) if (identities[index].Hosts.Length == 0 && bluetooth[index].Length == 0) throw new IOException("Android has no usable local address or Bluetooth identity.");
            string pcHosts = String.Join(",", LocalAddresses());
            ValidatePeerHosts(pcHosts);
            byte[] token = State.Random(32);
            bool firstSaved = false;
            try {
                for (int index = 0; index < 2; index++) {
                    int other = 1 - index;
                    var config = new Dictionary<string, object> { { "id", identities[other].Id }, { "pin", identities[other].Pin }, { "hosts", identities[other].Hosts }, { "bluetooth", bluetooth[other] }, { "secret", Convert.ToBase64String(token) } };
                    var transport = new Dictionary<string, object> { { "pcId", known.Single(value => value.Serial == targets[index].Serial).Id }, { "pcPin", state.Pin }, { "pcHosts", pcHosts } };
                    WriteSetup(targets[index].Prefix, "peer-setup", config, transport);
                    firstSaved = true;
                }
            } catch (IOException) {
                if (firstSaved) throw new IOException("One Android saved peer setup, but the second did not confirm. Allow USB setup on both and retry; existing PC pairing is unchanged.");
                throw;
            } finally { Array.Clear(token, 0, token.Length); }
        }
    }
}
