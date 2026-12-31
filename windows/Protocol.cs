using System;
using System.IO;
using System.Text;
using System.Diagnostics;

namespace WinClipSync {
    public sealed class Frame {
        public const int Magic = 0x554e4933;
        public const int Ack = 0x41434b32;
        public const int Hosts = 0x484f5331;
        public const int Peer = 0x50454552;
        public const int MaxControl = 4096;
        public const int MaxImage = 20 * 1024 * 1024;
        public const int MaxText = 1024 * 1024;
        public string Id;
        public int Kind;
        public int Remaining;
        public long Expires;
        public int Length;
        public byte[] Bytes;
        public long Created = Stopwatch.GetTimestamp();
        public string Source;

        public int Lifetime { get { return (int)Math.Max(0, Math.Min(Remaining - (Stopwatch.GetTimestamp() - Created) * 1000 / Stopwatch.Frequency, Expires - DateTimeOffset.UtcNow.ToUnixTimeMilliseconds())); } }

        public static Frame New(int kind, byte[] bytes) {
            if (bytes.Length <= 0 || bytes.Length > (kind == 1 ? MaxText : MaxImage)) throw new InvalidDataException("Content too large");
            return new Frame { Id = State.Hex(State.Random(16)), Kind = kind, Remaining = 120000, Expires = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 120000, Length = bytes.Length, Bytes = bytes };
        }

        public static void Number(Stream stream, int value) {
            byte[] bytes = { (byte)(value >> 24), (byte)(value >> 16), (byte)(value >> 8), (byte)value };
            stream.Write(bytes, 0, bytes.Length);
        }

        public static void Number64(Stream stream, long value) {
            byte[] bytes = BitConverter.GetBytes(value);
            if (BitConverter.IsLittleEndian) Array.Reverse(bytes);
            stream.Write(bytes, 0, bytes.Length);
        }

        public static byte[] IdBytes(string id) {
            if (id == null || id.Length != 32) throw new InvalidDataException("Invalid event ID");
            byte[] bytes = new byte[16];
            for (int index = 0; index < bytes.Length; index++) bytes[index] = Convert.ToByte(id.Substring(index * 2, 2), 16);
            return bytes;
        }

        public void Write(Stream stream) {
            int remaining = Lifetime;
            if (remaining <= 0 || remaining > 120000) throw new InvalidDataException("Expired item");
            using (var header = new MemoryStream(37)) {
                Number(header, Magic);
                byte[] id = IdBytes(Id); header.Write(id, 0, id.Length);
                header.WriteByte((byte)Kind); Number(header, remaining); Number64(header, Math.Min(Expires, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + remaining)); Number(header, Bytes.Length);
                stream.Write(header.GetBuffer(), 0, (int)header.Length);
            }
            stream.Write(Bytes, 0, Bytes.Length); stream.Flush();
        }

        public void Acknowledge(Stream stream, bool applied) {
            using (var packet = new MemoryStream(21)) {
                Number(packet, Ack);
                byte[] id = IdBytes(Id); packet.Write(id, 0, id.Length);
                packet.WriteByte((byte)(applied ? 1 : 2));
                stream.Write(packet.GetBuffer(), 0, (int)packet.Length); stream.Flush();
            }
        }

        public static int Int32(Stream input) {
            byte[] bytes = Read(input, 4);
            return (bytes[0] << 24) | (bytes[1] << 16) | (bytes[2] << 8) | bytes[3];
        }

        public static long Int64(Stream input) {
            byte[] bytes = Read(input, 8);
            if (BitConverter.IsLittleEndian) Array.Reverse(bytes);
            return BitConverter.ToInt64(bytes, 0);
        }

        public static byte[] Read(Stream input, int count) {
            if (count < 0 || count > MaxImage) throw new InvalidDataException("Invalid length");
            byte[] bytes = new byte[count];
            int offset = 0;
            while (offset < count) {
                int read = input.Read(bytes, offset, count - offset);
                if (read == 0) throw new EndOfStreamException();
                offset += read;
            }
            return bytes;
        }

        public static Frame Header(Stream input) {
            if (Int32(input) != Magic) throw new InvalidDataException("Invalid protocol");
            return Body(input);
        }

        public static Frame Body(Stream input) {
            string id = State.Hex(Read(input, 16));
            int kind = input.ReadByte();
            int remaining = Int32(input);
            long expires = Int64(input);
            int length = Int32(input);
            long utc = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (kind < 1 || kind > 3 || remaining <= 0 || remaining > 120000 || expires <= utc || expires > utc + 180000 || length <= 0 || length > (kind == 1 ? MaxText : MaxImage))
                throw new InvalidDataException("Invalid content header");
            return new Frame { Id = id, Kind = kind, Remaining = remaining, Expires = expires, Length = length };
        }

        public static string Text(byte[] bytes) { return new UTF8Encoding(false, true).GetString(bytes); }

        public void ValidateImage() {
            byte[] png = { 137, 80, 78, 71, 13, 10, 26, 10 };
            if (Kind == 2) {
                if (Bytes.Length < 24) throw new InvalidDataException("Invalid PNG");
                for (int index = 0; index < png.Length; index++) if (Bytes[index] != png[index]) throw new InvalidDataException("Invalid PNG");
                using (var stream = new MemoryStream(Bytes, 16, 8)) {
                    long width = (uint)Int32(stream);
                    long height = (uint)Int32(stream);
                    if (width <= 0 || height <= 0 || width > 16384 || height > 16384 || width * height > 32000000) throw new InvalidDataException("Image too large");
                }
            } else if (Kind != 3 || Bytes.Length < 4 || Bytes[0] != 255 || Bytes[1] != 216 || Bytes[2] != 255) {
                throw new InvalidDataException("Invalid image");
            }
        }
    }
}
