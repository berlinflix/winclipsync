using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Web.Script.Serialization;
using System.Net.Security;
using System.Net.Sockets;
using System.Net;
using System.Threading;
using System.Threading.Tasks;

namespace WinClipSync {
    public enum Link { Wifi, Bluetooth }

    public sealed class Session : IDisposable {
        public readonly string Device;
        public readonly Link Link;
        public readonly SslStream Stream;
        readonly Socket socket;
        readonly Func<bool> allowed;
        readonly Action<Frame> retry;
        readonly object writeLock = new object();
        readonly BlockingCollection<Frame> queue = new BlockingCollection<Frame>(1);
        readonly ConcurrentDictionary<string, TaskCompletionSource<int>> acknowledgements = new ConcurrentDictionary<string, TaskCompletionSource<int>>();
        readonly ConcurrentDictionary<string, TaskCompletionSource<Dictionary<string, object>>> controls = new ConcurrentDictionary<string, TaskCompletionSource<Dictionary<string, object>>>();
        public volatile bool Alive = true;

        public Session(string device, Link link, SslStream stream, Socket socket, Func<bool> allowed, Action<Frame> retry) {
            Device = device; Link = link; Stream = stream; this.socket = socket; this.allowed = allowed; this.retry = retry;
            var worker = new Thread(SendLoop) { IsBackground = true, Name = "winclipsync-send" };
            worker.Start();
        }

        public void Queue(Frame frame) {
            if (!Alive) return;
            Frame discarded;
            queue.TryTake(out discarded);
            try { queue.TryAdd(frame); } catch (InvalidOperationException) { }
        }

        void SendLoop() {
            Frame sending = null;
            try {
                foreach (Frame frame in queue.GetConsumingEnumerable()) {
                    if (frame.Lifetime <= 0 || !allowed()) continue;
                    var completion = new TaskCompletionSource<int>();
                    if (!acknowledgements.TryAdd(frame.Id, completion)) throw new InvalidDataException();
                    sending = frame;
                    try {
                        using (var deadline = new Timer(delegate { Dispose(); }, null, frame.Lifetime, Timeout.Infinite)) {
                            lock (writeLock) frame.Write(Stream);
                            // A phone that leaves Wi-Fi never closes its socket; stop waiting so the copy can go over Bluetooth.
                            int wait = Link == Link.Wifi ? Math.Min(10000, frame.Lifetime) : frame.Lifetime;
                            if (!completion.Task.Wait(Math.Max(1, wait))) throw new IOException("No acknowledgement");
                            completion.Task.GetAwaiter().GetResult();
                        }
                    } finally { TaskCompletionSource<int> removed; acknowledgements.TryRemove(frame.Id, out removed); }
                    sending = null;
                }
            } catch (Exception) {
                Dispose();
                // A newer copy may be waiting behind the stuck one; only the latest copy is resent.
                Frame queued;
                if (queue.TryTake(out queued)) retry(queued);
                if (sending != null) retry(sending);
            }
        }

        public void ReadAck() {
            string id = State.Hex(Frame.Read(Stream, 16));
            int result = Stream.ReadByte();
            TaskCompletionSource<int> completion;
            if ((result != 1 && result != 2) || !acknowledgements.TryGetValue(id, out completion)) throw new InvalidDataException("Unexpected acknowledgement");
            completion.TrySetResult(result);
        }

        // Sends one peer-pairing message and waits for the Android device's reply with the same request ID.
        public Dictionary<string, object> Control(Dictionary<string, object> message, int timeout) {
            string request = (string)message["request"];
            var reply = new TaskCompletionSource<Dictionary<string, object>>();
            if (!Alive || !controls.TryAdd(request, reply)) throw new IOException("Android connection unavailable");
            try {
                byte[] body = Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(message));
                if (body.Length > Frame.MaxControl) throw new InvalidDataException("Setup message too large");
                using (var packet = new MemoryStream()) {
                    Frame.Number(packet, Frame.Peer); Frame.Number(packet, body.Length); packet.Write(body, 0, body.Length);
                    using (var deadline = new Timer(delegate { Dispose(); }, null, 15000, Timeout.Infinite))
                        lock (writeLock) { Stream.Write(packet.GetBuffer(), 0, (int)packet.Length); Stream.Flush(); }
                }
                if (!reply.Task.Wait(timeout)) throw new IOException("An Android device did not answer. Keep WinClipSync open on both and try again.");
                return reply.Task.Result;
            } catch (AggregateException) {
                throw new IOException("An Android device disconnected during setup. Try again.");
            } finally { TaskCompletionSource<Dictionary<string, object>> removed; controls.TryRemove(request, out removed); }
        }

        public void ReadControl() {
            int length = Frame.Int32(Stream);
            if (length <= 0 || length > Frame.MaxControl) throw new InvalidDataException("Invalid setup message");
            byte[] body = Frame.Read(Stream, length);
            Dictionary<string, object> message;
            try { message = new JavaScriptSerializer { MaxJsonLength = Frame.MaxControl, RecursionLimit = 8 }.Deserialize<Dictionary<string, object>>(new UTF8Encoding(false, true).GetString(body)); }
            catch (ArgumentException) { throw new InvalidDataException("Invalid setup message"); }
            catch (InvalidOperationException) { throw new InvalidDataException("Invalid setup message"); }
            object request;
            TaskCompletionSource<Dictionary<string, object>> waiting;
            // A late reply after a timeout is ignored rather than closing the link.
            if (message != null && message.TryGetValue("request", out request) && request is string && controls.TryGetValue((string)request, out waiting)) waiting.TrySetResult(message);
        }

        public void Ack(Frame frame, bool applied) {
            lock (writeLock) frame.Acknowledge(Stream, applied);
        }

        public void AdvertiseHosts(string[] hosts) {
            try {
                if (hosts.Length > 4) throw new InvalidDataException("Too many addresses");
                using (var packet = new MemoryStream()) {
                    Frame.Number(packet, Frame.Hosts); packet.WriteByte((byte)hosts.Length);
                    foreach (string host in hosts) {
                        byte[] bytes = IPAddress.Parse(host).GetAddressBytes();
                        if (bytes.Length != 4 || bytes[0] == 0 || bytes[0] == 127 || bytes[0] >= 224) throw new InvalidDataException("Invalid address");
                        packet.Write(bytes, 0, bytes.Length);
                    }
                    using (var deadline = new Timer(delegate { Dispose(); }, null, 15000, Timeout.Infinite))
                        lock (writeLock) { Stream.Write(packet.GetBuffer(), 0, (int)packet.Length); Stream.Flush(); }
                }
            } catch (Exception) { Dispose(); }
        }

        public void Dispose() {
            Alive = false;
            queue.CompleteAdding();
            foreach (var waiting in acknowledgements.Values) waiting.TrySetException(new IOException("Connection closed"));
            foreach (var waiting in controls.Values) waiting.TrySetException(new IOException("Connection closed"));
            try { socket.Close(); } catch (ObjectDisposedException) { }
        }
    }
}
