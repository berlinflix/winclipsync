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
using System.Linq;

namespace WinClipSync {
    public sealed class Receiver : IDisposable {
        readonly State state;
        readonly Func<Frame, long, uint, bool> publish;
        readonly Action<string> status;
        readonly SemaphoreSlim slots = new SemaphoreSlim(8);
        readonly HashSet<string> seen = new HashSet<string>();
        readonly Queue<string> history = new Queue<string>();
        readonly HashSet<Socket> sockets = new HashSet<Socket>();
        readonly HashSet<string> bluetoothWorkers = new HashSet<string>();
        readonly HashSet<Session> sessions = new HashSet<Session>();
        readonly object gate = new object();
        Socket listener;
        volatile bool running = true;
        public volatile bool Paused;
        public volatile bool Locked;
        long order;
        long clipboardChanged;
        Frame latest;
        public long Latest { get { return Interlocked.Read(ref order); } }

        public void ClipboardChanged() {
            Interlocked.Exchange(ref clipboardChanged, Stopwatch.GetTimestamp());
            Interlocked.Increment(ref order);
        }

        public void Broadcast(Frame frame) {
            if (Paused || Locked || frame.Lifetime <= 0) return;
            if (frame.Kind == 1 && Privacy.BlockedText(Frame.Text(frame.Bytes))) return;
            Interlocked.Increment(ref order);
            lock (gate) {
                latest = frame;
                foreach (Session target in sessions.Where(session => session.Alive && session.Device != frame.Source)
                    .GroupBy(session => session.Device).Select(group => group.OrderBy(session => session.Link).First())) target.Queue(frame);
            }
        }

        // A copy whose link died unacknowledged goes out on the device's next live link, unless a newer copy replaced it.
        void Retry(string device, Frame frame) {
            lock (gate) {
                if (frame != latest || Paused || Locked || frame.Lifetime <= 0) return;
                Session target = sessions.Where(session => session.Alive && session.Device == device).OrderBy(session => session.Link).FirstOrDefault();
                if (target != null) target.Queue(frame);
            }
        }

        // Links two PC-paired Android devices over their authenticated PC sessions while both have Allow setup open.
        public void PairAndroidPeers() {
            Session[] targets;
            lock (gate) targets = sessions.Where(session => session.Alive).GroupBy(session => session.Device)
                .Select(group => group.OrderBy(session => session.Link).First()).ToArray();
            if (targets.Length != 2) throw new IOException("Exactly two paired Android devices must be connected to this PC over Wi-Fi or Bluetooth. Open WinClipSync on both, tap Allow setup, and try again.");
            var identities = new Dictionary<string, object>[2];
            for (int index = 0; index < 2; index++) {
                identities[index] = targets[index].Control(new Dictionary<string, object> { { "op", "identity" }, { "request", Guid.NewGuid().ToString("N") } }, 10000);
                if (identities[index].ContainsKey("error")) throw new IOException("On both Android devices, open WinClipSync and tap Allow setup for 60 seconds, then try again.");
                string pin = Field(identities[index], "pin");
                if (pin.Length != 64 || pin.Any(c => !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) || Field(identities[index], "id") != pin.Substring(0, 32))
                    throw new IOException("Invalid Android peer identity.");
                Usb.ValidatePeerHosts(Field(identities[index], "hosts"));
            }
            if (Field(identities[0], "id") == Field(identities[1], "id")) throw new IOException("Two distinct Android identities are required.");
            Device[] known = state.Devices();
            string[] bluetooth = targets.Select(target => known.Where(device => device.Id == target.Device).Select(device => device.Bluetooth ?? "").FirstOrDefault() ?? "").ToArray();
            for (int index = 0; index < 2; index++)
                if (Field(identities[index], "hosts").Length == 0 && bluetooth[index].Length == 0) throw new IOException("An Android device has no usable local address or Bluetooth identity.");
            string pcHosts = String.Join(",", Usb.LocalAddresses());
            Usb.ValidatePeerHosts(pcHosts);
            byte[] token = State.Random(32);
            bool firstSaved = false;
            try {
                for (int index = 0; index < 2; index++) {
                    Dictionary<string, object> other = identities[1 - index];
                    var config = new Dictionary<string, object> { { "id", Field(other, "id") }, { "pin", Field(other, "pin") }, { "hosts", Field(other, "hosts") }, { "bluetooth", bluetooth[1 - index] }, { "secret", Convert.ToBase64String(token) } };
                    Dictionary<string, object> reply = targets[index].Control(new Dictionary<string, object> {
                        { "op", "setup" }, { "request", Guid.NewGuid().ToString("N") }, { "config", config }, { "pcId", targets[index].Device }, { "pcPin", state.Pin }, { "pcHosts", pcHosts } }, 10000);
                    object result;
                    if (!reply.TryGetValue("result", out result) || !(result is int) || (int)result != 1)
                        throw new IOException("Android setup was declined. Tap Allow setup on both Android devices and try again within 60 seconds.");
                    firstSaved = true;
                }
            } catch (IOException) {
                if (firstSaved) throw new IOException("One Android device saved the link, but the other did not confirm. Tap Allow setup on both and try again; PC pairing is unchanged.");
                throw;
            } finally { Array.Clear(token, 0, token.Length); }
        }

        static string Field(Dictionary<string, object> message, string name) {
            object value;
            if (!message.TryGetValue(name, out value) || !(value is string)) throw new IOException("Invalid Android peer identity.");
            return (string)value;
        }

        public Receiver(State state, Func<Frame, long, uint, bool> publish, Action<string> status) {
            this.state = state; this.publish = publish; this.status = status;
        }

        [System.Runtime.InteropServices.DllImport("kernel32.dll")]
        static extern bool SetHandleInformation(IntPtr handle, int mask, int flags);

        // adb's background server inherits WinClipSync's handles and outlives it, so keep sockets out of child processes.
        static Socket Private(Socket socket) { SetHandleInformation(socket.Handle, 1, 0); return socket; }

        public void Start(IPAddress address, int port) {
            listener = Private(new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp));
            listener.Bind(new IPEndPoint(address, port));
            listener.Listen(8);
            var thread = new Thread(Accept) { IsBackground = true, Name = "winclipsync-wifi" };
            thread.Start();
            RefreshBluetooth();
        }

        public int Port { get { return ((IPEndPoint)listener.LocalEndPoint).Port; } }

        void Accept() {
            while (running) {
                try {
                    Socket socket = Private(listener.Accept());
                    if (!slots.Wait(0)) { socket.Dispose(); continue; }
                    lock (gate) sockets.Add(socket);
                    ThreadPool.QueueUserWorkItem(delegate {
                        try { Handle(socket, Link.Wifi); }
                        finally { lock (gate) sockets.Remove(socket); slots.Release(); }
                    });
                } catch (SocketException) { if (running) status("Wi-Fi listener unavailable"); }
                catch (ObjectDisposedException) { return; }
            }
        }

        public void RefreshBluetooth() {
            foreach (Device device in state.Devices()) {
                if (String.IsNullOrEmpty(device.Bluetooth)) continue;
                lock (gate) { if (!bluetoothWorkers.Add(device.Id)) continue; }
                var thread = new Thread(delegate() {
                    int retryDelay = 2000;
                    while (running && state.Authorized(device.Id, Convert.FromBase64String(device.Secret))) {
                        try {
                            var endpoint = new BluetoothEndpoint(device.Bluetooth);
                            if (!endpoint.HasSystemBond()) {
                                Thread.Sleep(60000);
                                continue;
                            }
                            using (var socket = Private(new Socket((AddressFamily)32, SocketType.Stream, (ProtocolType)3))) {
                                lock (gate) sockets.Add(socket);
                                try {
                                    try { socket.ReceiveBufferSize = 262144; }
                                    catch (SocketException failure) {
                                        if (failure.SocketErrorCode != SocketError.ProtocolOption && failure.SocketErrorCode != SocketError.OperationNotSupported && failure.SocketErrorCode != SocketError.InvalidArgument) throw;
                                    }
                                    socket.SetSocketOption((SocketOptionLevel)3, unchecked((SocketOptionName)0x80000001), 1);
                                    socket.SetSocketOption((SocketOptionLevel)3, (SocketOptionName)0x00000002, 1);
                                    using (var timeout = new Timer(delegate { try { socket.Close(); } catch (ObjectDisposedException) { } }, null, 15000, Timeout.Infinite)) {
                                        try { socket.Connect(endpoint); }
                                        catch (SocketException failure) {
                                            if (failure.SocketErrorCode != SocketError.AccessDenied) throw;
                                            status("Bluetooth authentication failed; check system pairing and restart WinClipSync");
                                            break;
                                        }
                                        timeout.Change(Timeout.Infinite, Timeout.Infinite);
                                    }
                                    if (Handle(socket, Link.Bluetooth)) retryDelay = 2000;
                                } finally { lock (gate) sockets.Remove(socket); }
                            }
                        } catch (Exception failure) {
                            var socketFailure = failure as SocketException;
                            if (socketFailure != null) status("Bluetooth retry; Windows error " + socketFailure.NativeErrorCode);
                            else if (!(failure is IOException || failure is ObjectDisposedException || failure is ArgumentException)) status("Bluetooth adapter unavailable");
                        }
                        if (running) Thread.Sleep(retryDelay);
                        retryDelay = Math.Min(retryDelay * 2, 60000);
                    }
                    lock (gate) bluetoothWorkers.Remove(device.Id);
                }) { IsBackground = true, Name = "winclipsync-bluetooth" };
                thread.Start();
            }
        }

        internal bool Handle(Socket socket, Link link) {
            bool authenticated = false;
            try {
                if (link != Link.Bluetooth) { socket.NoDelay = true; socket.ReceiveTimeout = 15000; socket.SendTimeout = 15000; }
                string route = link == Link.Wifi ? "Wi-Fi" : "Bluetooth";
                using (var stream = new NetworkStream(socket, true))
                using (var tls = new SslStream(stream, false)) {
                    using (var deadline = new Timer(delegate { try { socket.Close(); } catch (ObjectDisposedException) { } }, null, 10000, Timeout.Infinite)) {
                        tls.AuthenticateAsServer(state.Certificate, false, (SslProtocols)12288, false);
                        if (!tls.IsEncrypted || !tls.IsSigned || tls.CipherStrength < 128) throw new AuthenticationException();
                        if (Frame.Int32(tls) != Frame.Magic) throw new InvalidDataException();
                        string deviceId = Encoding.ASCII.GetString(Frame.Read(tls, 32));
                        byte[] secret = Frame.Read(tls, 32);
                        if (!state.Authorized(deviceId, secret)) throw new AuthenticationException();
                        tls.WriteByte(1);
                        authenticated = true;
                        deadline.Change(Timeout.Infinite, Timeout.Infinite);
                        if (link != Link.Bluetooth) socket.ReceiveTimeout = 0;
                        using (var session = new Session(deviceId, link, tls, socket, delegate { return running && !Paused && !Locked && state.Authorized(deviceId, secret); }, frame => Retry(deviceId, frame))) {
                        lock (gate) {
                            foreach (Session previous in sessions.Where(existing => existing.Device == deviceId && existing.Link == link).ToArray()) previous.Dispose();
                            sessions.Add(session);
                        }
                        if (link != Link.Wifi) session.AdvertiseHosts(Usb.LocalAddresses());
                        status("Connected securely over " + route);
                        try {
                        while (running && state.Authorized(deviceId, secret)) {
                            int marker = Frame.Int32(tls);
                            if (marker == Frame.Ack) { session.ReadAck(); continue; }
                            if (marker == Frame.Peer) { session.ReadControl(); continue; }
                            if (marker != Frame.Magic) throw new InvalidDataException("Invalid protocol");
                            Frame frame;
                            using (var headerDeadline = new Timer(delegate { try { socket.Close(); } catch (ObjectDisposedException) { } }, null, 15000, Timeout.Infinite))
                                frame = Frame.Body(tls);
                            frame.Source = deviceId;
                            string eventKey = deviceId + frame.Id;
                            bool duplicate;
                            lock (gate) duplicate = seen.Contains(eventKey);
                            long accepted = duplicate ? Latest : Interlocked.Increment(ref order);
                            uint sequence = Program.GetClipboardSequenceNumber();
                            var elapsed = Stopwatch.StartNew();
                            using (var transfer = new Timer(delegate { try { socket.Close(); } catch (ObjectDisposedException) { } }, null, Math.Min(frame.Remaining, 120000), Timeout.Infinite)) {
                                frame.Bytes = Frame.Read(tls, frame.Length);
                            }
                            long estimatedCopy = frame.Created - (120000L - frame.Remaining) * Stopwatch.Frequency / 1000;
                            bool permitted = !duplicate && !Paused && !Locked && accepted == Latest && Interlocked.Read(ref clipboardChanged) <= estimatedCopy && elapsed.ElapsedMilliseconds < frame.Remaining && frame.Lifetime > 0 && state.Authorized(deviceId, secret);
                            bool applied = permitted && publish(frame, accepted, sequence);
                            lock (gate) {
                                if (seen.Add(eventKey)) history.Enqueue(eventKey);
                                while (history.Count > 512) seen.Remove(history.Dequeue());
                            }
                            session.Ack(frame, applied);
                            if (applied) status("Received securely over " + route);
                        }
                        } finally {
                            lock (gate) sessions.Remove(session);
                        }
                        }
                    }
                }
            } catch (Exception failure) {
                if (!(failure is IOException || failure is SocketException || failure is AuthenticationException || failure is ObjectDisposedException || failure is InvalidDataException))
                    status("Connection failed; check device pairing");
            } finally { socket.Dispose(); }
            return authenticated;
        }

        public void NetworkChanged() {
            Session[] targets;
            lock (gate) targets = sessions.Where(session => session.Link == Link.Bluetooth && session.Alive).ToArray();
            foreach (Session session in targets) session.AdvertiseHosts(Usb.LocalAddresses());
            lock (gate) {
                foreach (Socket socket in sockets.Where(socket => socket.AddressFamily != (AddressFamily)32)) try { socket.Close(); } catch (ObjectDisposedException) { }
            }
        }

        public void Disconnect() {
            lock (gate) {
                foreach (Socket socket in sockets) try { socket.Close(); } catch (ObjectDisposedException) { }
            }
        }

        public void Dispose() { running = false; if (listener != null) listener.Dispose(); Disconnect(); }
    }
}
