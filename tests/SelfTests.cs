using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using Uni;

namespace Uni {
    public static partial class SelfTests {
        sealed class CountingStream : MemoryStream {
            public int Writes;
            public override void Write(byte[] bytes, int offset, int count) { Writes++; base.Write(bytes, offset, count); }
            public override void WriteByte(byte value) { Writes++; base.WriteByte(value); }
        }
        static void Assert(bool condition, string message) { if (!condition) throw new Exception(message); }
        static void Reject(Action action) {
            try { action(); } catch (IOException) { return; } catch (InvalidDataException) { return; } catch (DecoderFallbackException) { return; } catch (AuthenticationException) { return; }
            throw new Exception("Invalid input accepted");
        }
        static void CheckUsbSelection(string directory) {
            string sdk = Path.Combine(directory, "sdk");
            Directory.CreateDirectory(Path.Combine(sdk, "platform-tools"));
            File.Copy(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "AdbFixture.exe"), Path.Combine(sdk, "platform-tools", "adb.exe"));
            string previousSdk = Environment.GetEnvironmentVariable("ANDROID_HOME");
            string previousSerial = Environment.GetEnvironmentVariable("UNI_TEST_USB_SERIAL");
            try {
                Environment.SetEnvironmentVariable("ANDROID_HOME", sdk);
                Environment.SetEnvironmentVariable("UNI_TEST_USB_SERIAL", null);
                Reject(delegate { Usb.SelectSerial(); });
                Environment.SetEnvironmentVariable("UNI_TEST_USB_SERIAL", "test-usb-device");
                Assert(Usb.SelectSerial() == "test-usb-device", "USB device was not selected with wireless/emulator transports present");
                foreach (string invalid in new[] { "unknown", "emulator-5580", "192.0.2.1:5555", "serial extra", "serial;command" }) {
                    Environment.SetEnvironmentVariable("UNI_TEST_USB_SERIAL", invalid);
                    Reject(delegate { Usb.SelectSerial(); });
                }
            } finally {
                Environment.SetEnvironmentVariable("ANDROID_HOME", previousSdk);
                Environment.SetEnvironmentVariable("UNI_TEST_USB_SERIAL", previousSerial);
            }
            Console.WriteLine("USB selection checks passed: wireless-only/emulator inventory rejected, physical USB selected, unsafe identifiers rejected");
        }
        static void CheckPeerSetup() {
            string[] serials = { "android-a", "android-b" };
            string[] present = { @"USB\VID_0001&PID_0001\android-a", @"USB\VID_0001&PID_0001\android-b" };
            string inventory = "android-a device transport_id:1\nandroid-b device transport_id:2\nadb-test._adb-tls-connect._tcp device transport_id:3\n";
            var targets = Usb.SelectPeerTargets(inventory, present, serials);
            Assert(targets.Length == 2 && targets[0].Transport == 1 && targets[1].Transport == 2, "Setup selected the wrong USB transports");
            Reject(delegate { Usb.SelectPeerTargets(inventory, new[] { present[0] }, serials); });
            var helperTargets = Usb.SelectUsbTargets(inventory, new[] { present[0] }, serials);
            Assert(helperTargets.Length == 1 && helperTargets[0].Transport == 1, "Helper restart did not select the one present phone");
            Reject(delegate { Usb.SelectPeerTargets(inventory.Replace("transport_id:2", "transport_id:1"), present, serials); });
            Reject(delegate { Usb.SelectPeerTargets(inventory.Replace("android-b device", "android-b unauthorized"), present, serials); });
            string nonce = new string('a', 32);
            Assert(Usb.ParseSetupResult("Result: Bundle[{request=" + nonce + ", result=1}]", nonce) == 1, "Setup acknowledgement not recognized");
            Reject(delegate { Usb.ParseSetupResult("Result: Bundle[{request=" + nonce + ", result=1}]", new string('b', 32)); });
            string pin = new string('c', 64);
            string pcPin = new string('d', 64);
            var identity = new Dictionary<string, object> { { "id", pin.Substring(0, 32) }, { "pin", pin }, { "hosts", "192.168.1.5" }, { "pcId", nonce }, { "pcPin", pcPin } };
            string reply = "Result: Bundle[{identity=" + Convert.ToBase64String(Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(identity))) + "}]";
            Assert(Usb.ParsePeerIdentity(reply, nonce, pcPin).Pin == pin, "Correct Android peer identity was rejected");
            Reject(delegate { Usb.ParsePeerIdentity(reply, nonce, pin); });
            Reject(delegate { Usb.ValidatePeerHosts("192.168.1.5,127.0.0.1"); });
            Console.WriteLine("Peer setup checks passed for physical USB, exact PC trust, request correlation and bounded hints");
        }
        static void CheckStartup(string directory) {
            string application = Path.Combine(directory, "app folder", "Uni.exe");
            string shortcut = Path.Combine(directory, "startup", "Uni.lnk");
            string marker = Path.Combine(directory, "startup-working-directory.txt");
            Directory.CreateDirectory(Path.GetDirectoryName(application));
            File.Copy(typeof(SelfTests).Assembly.Location, application);
            Assert(!Startup.Enabled(shortcut, application), "Missing startup shortcut was enabled");
            Reject(delegate { Startup.SetEnabled("relative.lnk", application, true); });
            Reject(delegate { Startup.SetEnabled(shortcut, application + ".missing", true); });
            Startup.SetEnabled(shortcut, application, true);
            Assert(Startup.Enabled(shortcut, application), "Saved startup shortcut was not recognized");
            Assert(!Startup.Enabled(shortcut, application + ".other"), "Startup shortcut accepted another executable");
            string previousMarker = Environment.GetEnvironmentVariable("UNI_TEST_STARTUP_MARKER");
            try {
                Environment.SetEnvironmentVariable("UNI_TEST_STARTUP_MARKER", marker);
                using (var child = Process.Start(new ProcessStartInfo(shortcut) { UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden, WorkingDirectory = directory })) {
                    Assert(child != null, "Windows did not launch the startup shortcut");
                    if (!child.WaitForExit(10000)) { child.Kill(); throw new IOException("Startup shortcut launch timed out"); }
                    Assert(child.ExitCode == 0, "Startup shortcut fixture failed");
                }
                Assert(File.Exists(marker) && File.ReadAllText(marker) == Path.GetDirectoryName(application), "Startup shortcut did not launch the executable with its working folder and no arguments");
            } finally { Environment.SetEnvironmentVariable("UNI_TEST_STARTUP_MARKER", previousMarker); }
            Startup.SetEnabled(shortcut, application, false);
            Assert(!File.Exists(shortcut) && !Startup.Enabled(shortcut, application), "Disabling startup left its shortcut behind");
            Startup.SetEnabled(shortcut, application, false);
            Console.WriteLine("Startup checks passed: actual shortcut launch, spaced path, working folder, invalid targets and disable");
        }
        static void CheckIcon() {
            string root = Path.GetFullPath(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, @"..\.."));
            using (var actual = System.Drawing.Icon.ExtractAssociatedIcon(Path.Combine(root, @"dist\Uni.exe"))) {
                Assert(actual != null, "Windows executable has no icon");
                using (var actualPixels = actual.ToBitmap())
                using (var expectedPixels = new System.Drawing.Bitmap(Path.Combine(root, ".build", "logo-" + actual.Width + ".png"))) {
                    Assert(actualPixels.Size == expectedPixels.Size, "Windows executable icon has an unexpected size");
                    for (int row = 0; row < actualPixels.Height; row++)
                        for (int column = 0; column < actualPixels.Width; column++)
                            Assert(actualPixels.GetPixel(column, row).ToArgb() == expectedPixels.GetPixel(column, row).ToArgb(), "Windows executable icon differs from the shared Android logo");
                }
            }
            Console.WriteLine("Windows executable icon matches the shared vector artwork");
        }
        static void Number(Stream stream, int value) {
            stream.WriteByte((byte)(value >> 24)); stream.WriteByte((byte)(value >> 16)); stream.WriteByte((byte)(value >> 8)); stream.WriteByte((byte)value);
        }
        static int Ack(Stream stream) {
            Assert(Frame.Int32(stream) == Frame.Ack, "Invalid acknowledgement");
            Frame.Read(stream, 16);
            return stream.ReadByte();
        }
        static byte[] Packet(int kind, int remaining, int length, byte[] id, byte[] payload, long expires = 0) {
            using (var memory = new MemoryStream()) {
                Number(memory, Frame.Magic); memory.Write(id, 0, 16); memory.WriteByte((byte)kind); Number(memory, remaining);
                Frame.Number64(memory, expires == 0 ? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + remaining : expires); Number(memory, length);
                memory.Write(payload, 0, payload.Length); return memory.ToArray();
            }
        }
        static SslStream Connect(State state, Device device, int port, bool wrong, bool legacy = false) {
            var socket = new TcpClient(); socket.Connect(IPAddress.Loopback, port);
            var tls = new SslStream(socket.GetStream(), false, delegate(object sender, System.Security.Cryptography.X509Certificates.X509Certificate certificate, System.Security.Cryptography.X509Certificates.X509Chain chain, SslPolicyErrors errors) {
                return certificate != null && State.Equal(certificate.GetRawCertData(), state.Certificate.RawData);
            });
            tls.ReadTimeout = 5000;
            try { tls.AuthenticateAsClient("Uni", null, legacy ? SslProtocols.Tls12 : (SslProtocols)12288, false); }
            catch { tls.Dispose(); socket.Dispose(); throw; }
            Number(tls, Frame.Magic);
            byte[] id = Encoding.ASCII.GetBytes(device.Id); tls.Write(id, 0, id.Length);
            byte[] secret = Convert.FromBase64String(device.Secret); if (wrong) secret[0] ^= 1;
            tls.Write(secret, 0, secret.Length);
            return tls;
        }
        [STAThread] public static int Main(string[] arguments) {
            try {
                if (arguments.Length == 0) {
                    string marker = Environment.GetEnvironmentVariable("UNI_TEST_STARTUP_MARKER");
                    if (String.IsNullOrEmpty(marker)) throw new IOException("Self-tests require a test directory.");
                    File.WriteAllText(marker, Environment.CurrentDirectory);
                    return 0;
                }
                if (arguments[0] == "--pair-hardware") {
                    var local = new State(State.Folder);
                    Usb.Pair(local);
                    Console.WriteLine("Tablet pairing saved securely");
                    return 0;
                }
                if (arguments[0] == "--start-hardware") {
                    var local = new State(State.Folder);
                    try { Usb.StartHelper(local); }
                    finally { local.Certificate.Dispose(); }
                    Console.WriteLine("Clipboard helper start requested");
                    return 0;
                }
                if (arguments[0] == "--pair-android-hardware") {
                    var local = new State(State.Folder);
                    try { Usb.PairAndroidPeers(local); }
                    finally { local.Certificate.Dispose(); }
                    Console.WriteLine("Direct Android pairing saved securely");
                    return 0;
                }
                string directory = Path.GetFullPath(arguments[0]);
                CheckUsbSelection(directory);
                CheckPeerSetup();
                CheckStartup(directory);
                CheckIcon();
                CheckAndroidHub(directory);
                CheckBluetoothRetry(directory, false);
                CheckBluetoothRetry(directory, true);
                CheckPortReleased(directory);
                var state = new State(directory);
                var device = new Device { Id = Guid.NewGuid().ToString("N"), Secret = Convert.ToBase64String(State.Random(32)), Serial = "self-test" };
                state.Add(device);
                var restored = new State(directory);
                Assert(restored.Pin == state.Pin && restored.Authorized(device.Id, Convert.FromBase64String(device.Secret)), "Protected state round trip failed");
                Assert(!state.Authorized(new string('a', 32), new byte[32]), "Unknown peer accepted");
                Assert(!state.Authorized(device.Id, new byte[32]), "Incorrect secret accepted");
                var legacyState = new Dictionary<string, object> { { "Certificate", state.Saved.Certificate }, { "Devices", state.Saved.Devices }, { "Relay", new Dictionary<string, object> { { "Host", "unused.example" } } } };
                byte[] oldState = Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(legacyState));
                File.WriteAllBytes(Path.Combine(directory, "identity.bin"), System.Security.Cryptography.ProtectedData.Protect(oldState, null, System.Security.Cryptography.DataProtectionScope.CurrentUser));
                Array.Clear(oldState, 0, oldState.Length);
                var migrated = new State(directory);
                Assert(migrated.Pin == state.Pin && migrated.Authorized(device.Id, Convert.FromBase64String(device.Secret)), "Removing obsolete configuration reset device trust");
                migrated.Certificate.Dispose();
                Usb.VerifyDigest(ApkIdentity.Sha256 + "  /data/app/uni/base.apk\n");
                Usb.VerifyDigest(ApkIdentity.Sha256.ToUpperInvariant() + "  /data/app/uni/base.apk\n");
                Reject(delegate { Usb.VerifyDigest(new string('0', 64) + "  /data/app/uni/base.apk"); });
                Reject(delegate { Usb.VerifyDigest("missing digest"); });
                Reject(delegate { Usb.VerifyDigest(ApkIdentity.Sha256 + "  /data/app/uni/base.apk\nextra output"); });
                Frame batched = Frame.New(1, Encoding.UTF8.GetBytes("batch test"));
                using (var writes = new CountingStream()) {
                    batched.Write(writes);
                    Assert(writes.Writes == 2, "Frame header was split into tiny transport writes");
                    writes.Position = 0;
                    Frame header = Frame.Header(writes);
                    Assert(header.Id == batched.Id && Frame.Text(Frame.Read(writes, header.Length)) == "batch test", "Batched frame changed bytes");
                }
                foreach (bool applied in new[] { true, false }) using (var writes = new CountingStream()) {
                    batched.Acknowledge(writes, applied);
                    Assert(writes.Writes == 1 && writes.Length == 21, "Acknowledgement was split into tiny transport writes");
                    writes.Position = 0;
                    Assert(Frame.Int32(writes) == Frame.Ack && State.Hex(Frame.Read(writes, 16)) == batched.Id && writes.ReadByte() == (applied ? 1 : 2), "Acknowledgement changed bytes");
                }
                Frame prepared = Frame.New(1, Encoding.UTF8.GetBytes("delayed preparation"));
                prepared.Created -= System.Diagnostics.Stopwatch.Frequency * 30;
                prepared.Expires -= 30000;
                using (var encoded = new MemoryStream()) {
                    prepared.Write(encoded); encoded.Position = 0;
                    Frame aged = Frame.Header(encoded);
                    Assert(aged.Remaining <= 90000 && aged.Expires <= prepared.Expires, "Preparation or forwarding restarted copy age");
                }
                using (var image = new System.Drawing.Bitmap(2, 2))
                using (var encoded = new MemoryStream()) {
                    image.Save(encoded, System.Drawing.Imaging.ImageFormat.Png);
                    byte[] png = encoded.ToArray();
                    Assert(State.Equal(ClipboardWatch.CopiedPng(png).Bytes, png), "Byte-array PNG changed");
                    Assert(State.Equal(ClipboardWatch.CopiedPng(encoded).Bytes, png), "Stream PNG changed");
                    Reject(delegate { ClipboardWatch.CopiedPng(new object()); });
                    Reject(delegate { ClipboardWatch.CopiedPng(new byte[24]); });
                    Reject(delegate { ClipboardWatch.CopiedPng(new byte[Frame.MaxImage + 1]); });
                }
                Reject(delegate { Frame.Header(new MemoryStream(Packet(1, 120000, -1, new byte[16], new byte[0]))); });
                Reject(delegate { Frame.Header(new MemoryStream(Packet(2, 120000, Frame.MaxImage + 1, new byte[16], new byte[0]))); });
                Reject(delegate { Frame.Header(new MemoryStream(Packet(4, 120000, 1, new byte[16], new byte[1]))); });
                Reject(delegate { Frame.Header(new MemoryStream(Packet(1, 0, 1, new byte[16], new byte[1]))); });
                Reject(delegate { Frame.Read(new MemoryStream(new byte[1]), 2); });
                byte[] legacy = Packet(1, 120000, 1, new byte[16], new byte[1]); legacy[3] = 0x32;
                Reject(delegate { Frame.Header(new MemoryStream(legacy)); });
                Reject(delegate { Frame.Header(new MemoryStream(Packet(1, 120000, 1, new byte[16], new byte[1], DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - 1))); });
                Reject(delegate { Frame.Header(new MemoryStream(Packet(1, 120000, 1, new byte[16], new byte[1], DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 190000))); });
                byte[] delayed = Packet(1, 120000, 1, new byte[16], new byte[1], DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 20);
                Thread.Sleep(40);
                Reject(delegate { Frame.Header(new MemoryStream(delayed)); });
                Reject(delegate { Frame.Text(new byte[] { 255 }); });
                Reject(delegate { new Frame { Kind = 2, Bytes = new byte[24] }.ValidateImage(); });
                byte[] huge = new byte[24];
                Array.Copy(new byte[] { 137, 80, 78, 71, 13, 10, 26, 10 }, huge, 8); huge[16] = 127; huge[20] = 127;
                Reject(delegate { new Frame { Kind = 2, Bytes = huge }.ValidateImage(); });
                foreach (string secret in new[] { "password: example-secret", "123456", "https://example.com/?access_token=private", "MixedCase123!", "-----BEGIN PRIVATE KEY-----" }) Assert(Privacy.BlockedText(secret), "Sensitive pattern accepted");
                foreach (string ordinary in new[] { "hello world", "https://example.com/alpha", "नमस्ते 🌍" }) Assert(!Privacy.BlockedText(ordinary), "Ordinary text blocked");
                Assert(Privacy.BlockedSource("Bitwarden") && !Privacy.BlockedSource("chrome"), "Source filter failed");
                int delivered = 0;
                bool android = arguments.Length > 1 && arguments[1] == "--android";
                bool screenshots = android && arguments.Length > 2 && arguments[2] == "--screenshots";
                bool androidText = false;
                bool androidResumed = false;
                byte[] androidImage = null;
                using (var receiver = new Receiver(state, delegate(Frame frame, long order, uint sequence) {
                    if (android && delivered >= 1) {
                        if (frame.Kind == 1) {
                            Assert(!androidText || !androidResumed && File.Exists(Path.Combine(directory, "android-resume-allowed.ok")), "Android text echoed or duplicated");
                            Assert(Frame.Text(frame.Bytes) == "Uni Android background test नमस्ते 🌍", "Android text changed");
                            if (androidText) androidResumed = true;
                            androidText = true;
                        }
                        else if (screenshots && androidResumed && androidImage != null) {
                            frame.ValidateImage();
                            if (File.Exists(Path.Combine(directory, "android-native-screenshot.ok"))) {
                                using (var sha = System.Security.Cryptography.SHA256.Create())
                                    File.WriteAllText(Path.Combine(directory, "android-native-screenshot.sha256"), State.Hex(sha.ComputeHash(frame.Bytes)));
                            } else Assert(frame.Kind == 2 && State.Equal(frame.Bytes, androidImage), "Screenshot PNG bytes changed");
                        }
                        else {
                            Assert(androidImage == null, "Android image duplicated");
                            frame.ValidateImage();
                            using (var memory = new MemoryStream(frame.Bytes))
                            using (var decoded = System.Drawing.Image.FromStream(memory)) Assert(decoded.Width > 0 && decoded.Height > 0, "Invalid screenshot");
                            androidImage = frame.Bytes;
                            File.WriteAllText(Path.Combine(directory, "android-image-timing.txt"), System.Diagnostics.Stopwatch.GetTimestamp().ToString());
                        }
                        File.AppendAllText(Path.Combine(directory, "android-received.txt"), "kind=" + frame.Kind + " bytes=" + frame.Bytes.Length + Environment.NewLine);
                    }
                    Interlocked.Increment(ref delivered); return true;
                }, delegate(string status) { })) {
                    receiver.Start(IPAddress.Loopback, android ? 42173 : 0);
                    Reject(delegate { using (Connect(state, device, receiver.Port, false, true)) { } });
                    using (SslStream tls = Connect(state, device, receiver.Port, true)) {
                        bool denied = false;
                        try { denied = tls.ReadByte() != 1; } catch (IOException) { denied = true; }
                        Assert(denied, "Wrong credentials accepted over TLS");
                    }
                    byte[] payload = Encoding.UTF8.GetBytes("Secure Unicode नमस्ते 🌍");
                    byte[] packet = Packet(1, 120000, payload.Length, State.Random(16), payload);
                    using (SslStream tls = Connect(state, device, receiver.Port, false)) {
                        Assert(tls.ReadByte() == 1, "Authorization failed");
                        tls.Write(packet, 0, packet.Length); Assert(Ack(tls) == 1, "Delivery failed");
                        tls.Write(packet, 0, packet.Length); Assert(Ack(tls) == 2, "Duplicate delivered twice");
                        receiver.ClipboardChanged();
                        packet = Packet(1, 1000, payload.Length, State.Random(16), payload);
                        tls.Write(packet, 0, packet.Length); Assert(Ack(tls) == 2, "Older queued copy replaced a newer local copy");
                        receiver.Locked = true;
                        packet = Packet(1, 120000, payload.Length, State.Random(16), payload);
                        tls.Write(packet, 0, packet.Length); Assert(Ack(tls) == 2, "Locked destination accepted data");
                        receiver.Locked = false;
                        receiver.Paused = true;
                        packet = Packet(1, 120000, payload.Length, State.Random(16), payload);
                        tls.Write(packet, 0, packet.Length); Assert(Ack(tls) == 2, "Paused destination accepted data");
                        receiver.Paused = false;
                    }
                    Assert(delivered == 1, "Unexpected publication count");
                    Console.WriteLine("Windows checks passed: DPAPI, certificate pin, TLS, auth rejection, duplicate, lock/pause, limits");
                    if (android) {
                        var config = new Dictionary<string, object> { { "hosts", "10.0.2.2" }, { "id", device.Id }, { "secret", device.Secret }, { "pin", state.Pin } };
                        File.WriteAllText(Path.Combine(directory, "android-config.txt"), Convert.ToBase64String(Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(config))));
                        Console.WriteLine("Android receiver ready");
                        DateTime end = DateTime.UtcNow.AddMinutes(8);
                        bool sentStale = false, sentText = false, sentImage = false, sentPaused = false, sentScreenshotBaseline = false;
                        while (!File.Exists(Path.Combine(directory, "android-verified.ok")) && DateTime.UtcNow < end) {
                            int count = Interlocked.CompareExchange(ref delivered, 0, 0);
                            if (count >= 2 && !sentStale) {
                                Frame stale = Frame.New(1, Encoding.UTF8.GetBytes("Uni stale test")); stale.Remaining = 60000;
                                receiver.Broadcast(stale); sentStale = true;
                                File.WriteAllText(Path.Combine(directory, "android-stale-sent.ok"), "sent");
                            }
                            if (count >= 2 && !sentText && File.Exists(Path.Combine(directory, "android-stale-verified.ok"))) {
                                receiver.Broadcast(Frame.New(1, Encoding.UTF8.GetBytes("Uni PC to Android test"))); sentText = true;
                                File.WriteAllText(Path.Combine(directory, "android-fresh-sent.ok"), "sent");
                            }
                            if (count >= 3 && !sentImage) { receiver.Broadcast(Frame.New(2, androidImage)); sentImage = true; }
                            if (!sentPaused && File.Exists(Path.Combine(directory, "android-paused.ok"))) {
                                receiver.Broadcast(Frame.New(1, Encoding.UTF8.GetBytes("Uni paused PC test"))); sentPaused = true;
                                File.WriteAllText(Path.Combine(directory, "android-paused-sent.ok"), "sent");
                            }
                            if (screenshots && count >= 4 && !sentScreenshotBaseline && File.Exists(Path.Combine(directory, "android-screenshot-baseline.ok"))) {
                                receiver.Broadcast(Frame.New(2, androidImage)); sentScreenshotBaseline = true;
                            }
                            if (screenshots && File.Exists(Path.Combine(directory, "android-disconnect.ok")) && !File.Exists(Path.Combine(directory, "android-disconnected.ok"))) {
                                receiver.Disconnect();
                                File.WriteAllText(Path.Combine(directory, "android-disconnected.ok"), "done");
                            }
                            Thread.Sleep(100);
                        }
                        Assert(delivered == (screenshots ? 9 : 4) && androidText && androidResumed && androidImage != null && sentStale && sentText && sentImage && sentPaused && (!screenshots || sentScreenshotBaseline) && File.Exists(Path.Combine(directory, "android-verified.ok")), "Bidirectional clipboard checks did not finish");
                        Console.WriteLine("Android/Windows bidirectional text/images, stale-copy and pause/resume checks passed");
                    }
                    if (arguments.Length > 1 && arguments[1] == "--interop") {
                        string pairing = Path.Combine(directory, "interop.properties");
                        File.WriteAllLines(pairing, new[] { "port=" + receiver.Port, "pin=" + state.Pin, "id=" + device.Id, "secret=" + device.Secret });
                        Console.WriteLine("Interop receiver ready");
                        DateTime end = DateTime.UtcNow.AddSeconds(60);
                        while (delivered < 2 && DateTime.UtcNow < end) Thread.Sleep(100);
                        Assert(delivered == 2, "Java-to-Windows transfer did not complete");
                        Console.WriteLine("Java-to-Windows pinned TLS interoperability passed");
                    }
                }
                return 0;
            } catch (Exception failure) { Console.Error.WriteLine(failure.ToString()); return 1; }
        }
    }
}
