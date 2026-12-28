using System;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Text;
using System.Threading;

namespace Uni {
    public static partial class SelfTests {
        static byte[] AndroidCopy(SslStream source, int kind, byte[] bytes) {
            byte[] id = State.Random(16);
            long expiry = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 60000;
            byte[] packet = Packet(kind, 60000, bytes.Length, id, bytes, expiry);
            source.Write(packet, 0, packet.Length);
            Assert(Ack(source) == 1, "Hub declined a fresh authorized copy");
            return packet;
        }

        static void CheckPcCopy(SslStream destination, Frame sent) {
            Frame forwarded = Frame.Header(destination);
            forwarded.Bytes = Frame.Read(destination, forwarded.Length);
            Assert(forwarded.Id == sent.Id && forwarded.Kind == sent.Kind && State.Equal(forwarded.Bytes, sent.Bytes), "PC changed the event or payload");
            Assert(forwarded.Remaining > 0 && forwarded.Remaining <= sent.Remaining && forwarded.Expires <= sent.Expires && forwarded.Lifetime > 0, "PC restarted the copy lifetime");
            forwarded.Acknowledge(destination, true);
        }

        static void NoHubFrames(SslStream stream) {
            stream.ReadTimeout = 300;
            try {
                int unexpected = stream.ReadByte();
                Assert(false, unexpected < 0 ? "Hub session closed unexpectedly" : "Hub echoed or forwarded blocked data");
            } catch (IOException failure) {
                Exception cause = failure;
                while (cause != null && !(cause is SocketException)) cause = cause.InnerException;
                Assert(cause != null && ((SocketException)cause).SocketErrorCode == SocketError.TimedOut, "Hub session failed instead of remaining quiet");
            }
        }

        static void CheckAndroidHub(string directory) {
            var state = new State(Path.Combine(directory, "android-hub"));
            var first = new Device { Id = Guid.NewGuid().ToString("N"), Secret = Convert.ToBase64String(State.Random(32)), Serial = "hub-android-a" };
            var second = new Device { Id = Guid.NewGuid().ToString("N"), Secret = Convert.ToBase64String(State.Random(32)), Serial = "hub-android-b" };
            state.Add(first); state.Add(second);
            int publications = 0, connections = 0;
            try {
                using (var ready = new ManualResetEventSlim())
                using (var receiver = new Receiver(state, delegate(Frame frame, long order, uint sequence) { Interlocked.Increment(ref publications); return true; }, delegate(string status) {
                    if (status == "Connected securely over Wi-Fi" && Interlocked.Increment(ref connections) == 2) ready.Set();
                })) {
                    receiver.Start(IPAddress.Loopback, 0);
                    var impersonator = new Device { Id = first.Id, Secret = second.Secret };
                    using (SslStream wrong = Connect(state, impersonator, receiver.Port, false)) {
                        bool denied;
                        try { denied = wrong.ReadByte() != 1; } catch (IOException) { denied = true; }
                        Assert(denied, "Hub accepted another device's secret");
                    }
                    using (SslStream firstLink = Connect(state, first, receiver.Port, false))
                    using (SslStream secondLink = Connect(state, second, receiver.Port, false)) {
                        Assert(firstLink.ReadByte() == 1 && secondLink.ReadByte() == 1, "Hub device authorization failed");
                        Assert(firstLink.SslProtocol == (SslProtocols)12288 && secondLink.SslProtocol == (SslProtocols)12288, "Hub did not use pinned TLS 1.3");
                        Assert(ready.Wait(5000), "Hub sessions were not registered");
                        byte[] text = Encoding.UTF8.GetBytes("Android hub नमस्ते 🌍");
                        byte[] png;
                        using (var image = new System.Drawing.Bitmap(2, 2))
                        using (var encoded = new MemoryStream()) {
                            image.SetPixel(0, 0, System.Drawing.Color.FromArgb(128, 30, 150, 210));
                            image.SetPixel(1, 1, System.Drawing.Color.Coral);
                            image.Save(encoded, System.Drawing.Imaging.ImageFormat.Png);
                            png = encoded.ToArray();
                        }
                        byte[] duplicate = AndroidCopy(firstLink, 1, text);
                        AndroidCopy(firstLink, 2, png);
                        AndroidCopy(secondLink, 1, text);
                        AndroidCopy(secondLink, 2, png);
                        Frame pcText = Frame.New(1, text);
                        receiver.Broadcast(pcText);
                        CheckPcCopy(firstLink, pcText);
                        CheckPcCopy(secondLink, pcText);
                        Frame pcImage = Frame.New(2, png);
                        receiver.Broadcast(pcImage);
                        CheckPcCopy(firstLink, pcImage);
                        CheckPcCopy(secondLink, pcImage);
                        firstLink.Write(duplicate, 0, duplicate.Length);
                        Assert(Ack(firstLink) == 2, "Hub accepted a duplicate source event");
                        receiver.Paused = true;
                        byte[] blocked = Packet(1, 60000, text.Length, State.Random(16), text);
                        firstLink.Write(blocked, 0, blocked.Length);
                        Assert(Ack(firstLink) == 2, "Paused hub accepted a copy");
                        receiver.Paused = false;
                        receiver.Locked = true;
                        blocked = Packet(1, 60000, text.Length, State.Random(16), text);
                        firstLink.Write(blocked, 0, blocked.Length);
                        Assert(Ack(firstLink) == 2, "Locked hub accepted a copy");
                        receiver.Locked = false;
                        Assert(Volatile.Read(ref publications) == 4, "Blocked or duplicate hub data was published");
                        using (SslStream replacement = Connect(state, first, receiver.Port, false)) {
                            Assert(replacement.ReadByte() == 1 && SpinWait.SpinUntil(() => Volatile.Read(ref connections) == 3, 5000), "Reconnected device was not registered");
                            firstLink.ReadTimeout = 1000;
                            try { Assert(firstLink.ReadByte() < 0, "Old device session received data after replacement"); }
                            catch (IOException failure) {
                                Exception cause = failure;
                                while (cause != null && !(cause is SocketException)) cause = cause.InnerException;
                                Assert(cause == null || ((SocketException)cause).SocketErrorCode != SocketError.TimedOut, "Old device session remained alive after authenticated reconnect");
                            }
                            Frame freshText = Frame.New(1, text);
                            receiver.Broadcast(freshText);
                            CheckPcCopy(replacement, freshText);
                            CheckPcCopy(secondLink, freshText);
                            Frame freshImage = Frame.New(2, png);
                            receiver.Broadcast(freshImage);
                            CheckPcCopy(replacement, freshImage);
                            CheckPcCopy(secondLink, freshImage);
                            NoHubFrames(replacement);
                            NoHubFrames(secondLink);
                        }
                    }
                }
            } finally { state.Certificate.Dispose(); }
            Console.WriteLine("Two-device PC checks passed: authenticated reconnect replaces stale session, text/PNG fanout, no inbound rebroadcast, unchanged IDs/bytes/expiry, duplicate and pause/lock rejection");
        }

        static void CheckBluetoothRetry(string directory, bool newerCopy) {
            var state = new State(Path.Combine(directory, newerCopy ? "bluetooth-retry-newer" : "bluetooth-retry"));
            var phone = new Device { Id = Guid.NewGuid().ToString("N"), Secret = Convert.ToBase64String(State.Random(32)), Serial = "retry-android" };
            state.Add(phone);
            var radioListener = new TcpListener(IPAddress.Loopback, 0);
            try {
                using (var linked = new CountdownEvent(2))
                using (var receiver = new Receiver(state, delegate(Frame frame, long order, uint sequence) { return true; }, delegate(string status) {
                    if (status.StartsWith("Connected securely over ")) try { linked.Signal(); } catch (InvalidOperationException) { }
                })) {
                    receiver.Start(IPAddress.Loopback, 0);
                    radioListener.Start();
                    // A loopback socket stands in for the phone's Bluetooth RFCOMM link.
                    ThreadPool.QueueUserWorkItem(delegate { try { receiver.Handle(radioListener.AcceptSocket(), Link.Bluetooth); } catch (Exception) { } });
                    using (SslStream wifi = Connect(state, phone, receiver.Port, false))
                    using (SslStream radio = Connect(state, phone, ((IPEndPoint)radioListener.LocalEndpoint).Port, false)) {
                        Assert(wifi.ReadByte() == 1 && radio.ReadByte() == 1 && linked.Wait(5000), "Retry test links were not registered");
                        Assert(Frame.Int32(radio) == Frame.Hosts, "Bluetooth link did not receive address hints");
                        Frame.Read(radio, radio.ReadByte() * 4);
                        Frame copy = Frame.New(1, Encoding.UTF8.GetBytes("Uni Bluetooth retry"));
                        var elapsed = System.Diagnostics.Stopwatch.StartNew();
                        receiver.Broadcast(copy);
                        Assert(Frame.Header(wifi).Id == copy.Id, "Copy did not prefer the Wi-Fi link");
                        // The phone has left Wi-Fi, so that copy is never acknowledged.
                        if (newerCopy) {
                            // A second copy waits behind the stuck one; only this newer copy may go out over Bluetooth.
                            copy = Frame.New(1, Encoding.UTF8.GetBytes("Uni Bluetooth retry, newer copy"));
                            receiver.Broadcast(copy);
                        }
                        radio.ReadTimeout = 15000;
                        CheckPcCopy(radio, copy);
                        Assert(elapsed.ElapsedMilliseconds >= 9000 && elapsed.ElapsedMilliseconds < 14000, "Unacknowledged Wi-Fi copy did not move to Bluetooth after about 10 seconds");
                        NoHubFrames(radio);
                        Assert(SpinWait.SpinUntil(delegate {
                            try { wifi.ReadTimeout = 200; return wifi.ReadByte() < 0; } catch (IOException) { return true; }
                        }, 3000), "Dead Wi-Fi link stayed open after its copy moved to Bluetooth");
                    }
                }
            } finally { radioListener.Stop(); state.Certificate.Dispose(); }
            Console.WriteLine(newerCopy ? "Bluetooth retry check passed: of two copies stuck behind a dead Wi-Fi link, only the newer went out over Bluetooth"
                : "Bluetooth retry check passed: an unacknowledged Wi-Fi copy went out once over Bluetooth after about 10 seconds");
        }

        static void CheckPortReleased(string directory) {
            var state = new State(Path.Combine(directory, "port-release"));
            System.Diagnostics.Process child = null;
            try {
                int port;
                using (var receiver = new Receiver(state, delegate(Frame frame, long order, uint sequence) { return true; }, delegate(string status) { })) {
                    receiver.Start(IPAddress.Loopback, 0);
                    port = receiver.Port;
                    // Started like adb: redirected output makes Windows pass inheritable handles to the child.
                    child = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("cmd.exe", "/c ping -n 8 127.0.0.1") { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true });
                }
                var probe = new TcpListener(IPAddress.Loopback, port);
                try { probe.Start(); } catch (SocketException) { Assert(false, "A child process kept Uni's listening port open after Uni stopped"); }
                finally { probe.Stop(); }
            } finally {
                if (child != null) { if (!child.HasExited) child.Kill(); child.Dispose(); }
                state.Certificate.Dispose();
            }
            Console.WriteLine("Port release check passed: child processes do not inherit Uni's sockets");
        }
    }
}
