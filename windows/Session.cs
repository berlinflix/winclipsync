using System;
using System.Collections.Concurrent;
using System.IO;
using System.Net.Security;
using System.Net.Sockets;
using System.Net;
using System.Threading;
using System.Threading.Tasks;

namespace Uni {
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
        public volatile bool Alive = true;

        public Session(string device, Link link, SslStream stream, Socket socket, Func<bool> allowed, Action<Frame> retry) {
            Device = device; Link = link; Stream = stream; this.socket = socket; this.allowed = allowed; this.retry = retry;
            var worker = new Thread(SendLoop) { IsBackground = true, Name = "uni-send" };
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
            try { socket.Close(); } catch (ObjectDisposedException) { }
        }
    }
}
