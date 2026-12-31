using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Forms;

namespace WinClipSync {
    public sealed class ClipboardWatch : Control {
        [DllImport("user32.dll")] static extern bool AddClipboardFormatListener(IntPtr window);
        [DllImport("user32.dll")] static extern bool RemoveClipboardFormatListener(IntPtr window);
        [DllImport("user32.dll")] static extern IntPtr GetClipboardOwner();
        [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
        readonly Receiver receiver;
        readonly Action<string> status;
        readonly Timer retry = new Timer { Interval = 15 };
        int attempts;
        uint sequence;
        long copiedAt;
        long expires;

        public ClipboardWatch(Receiver receiver, Action<string> status) {
            this.receiver = receiver; this.status = status;
            sequence = Program.GetClipboardSequenceNumber();
            IntPtr handle = Handle;
            if (!AddClipboardFormatListener(handle)) throw new InvalidOperationException("Clipboard listener unavailable");
            retry.Tick += delegate { retry.Stop(); CaptureClipboard(); };
        }

        protected override void WndProc(ref Message message) {
            base.WndProc(ref message);
            if (message.Msg == 0x031d) {
                uint current = Program.GetClipboardSequenceNumber();
                if (current == sequence) return;
                sequence = current;
                copiedAt = Stopwatch.GetTimestamp();
                expires = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 120000;
                receiver.ClipboardChanged(); attempts = 0; retry.Stop(); retry.Interval = 15; retry.Start();
            }
        }

        void CaptureClipboard() {
            if (receiver.Paused || receiver.Locked || sequence != Program.GetClipboardSequenceNumber()) return;
            try {
                IDataObject data = Clipboard.GetDataObject();
                if (data == null || data.GetDataPresent("WinClipSyncOrigin") || data.GetDataPresent("ExcludeClipboardContentFromMonitorProcessing") || ZeroMarker(data, "CanUploadToCloudClipboard") || ZeroMarker(data, "CanIncludeInClipboardHistory")) return;
                uint process;
                GetWindowThreadProcessId(GetClipboardOwner(), out process);
                if (process != 0) {
                    try { using (Process owner = Process.GetProcessById((int)process)) if (Privacy.BlockedSource(owner.ProcessName)) return; }
                    catch (ArgumentException) { }
                    catch (System.ComponentModel.Win32Exception) { }
                }
                Frame frame = null;
                if (data.GetDataPresent(DataFormats.UnicodeText) && !data.GetDataPresent("PNG") && !data.GetDataPresent(DataFormats.Bitmap)) {
                    string text = data.GetData(DataFormats.UnicodeText) as string;
                    if (Privacy.BlockedText(text)) { status("Sensitive copy withheld"); return; }
                    frame = Frame.New(1, Encoding.UTF8.GetBytes(text));
                } else if (data.GetDataPresent("PNG")) {
                    frame = CopiedPng(data.GetData("PNG"));
                } else if (data.GetDataPresent(DataFormats.Bitmap)) {
                    using (Image image = data.GetData(DataFormats.Bitmap) as Image) {
                        if (image == null || image.Width > 16384 || image.Height > 16384 || (long)image.Width * image.Height > 32000000) throw new InvalidDataException("Image too large");
                        using (var memory = new MemoryStream()) { image.Save(memory, ImageFormat.Png); frame = Frame.New(2, memory.ToArray()); }
                    }
                }
                if (frame != null && sequence == Program.GetClipboardSequenceNumber()) {
                    frame.Created = copiedAt;
                    frame.Expires = expires;
                    receiver.Broadcast(frame);
                }
            } catch (ExternalException) { if (++attempts < 5) { retry.Interval = 60; retry.Start(); } }
            catch (Exception failure) {
                if (failure is IOException || failure is InvalidDataException || failure is ArgumentException) status("Clipboard content is unsupported or too large");
            }
        }

        internal static Frame CopiedPng(object value) {
            byte[] bytes = value as byte[];
            if (bytes == null) {
                var source = value as Stream;
                if (source == null) throw new InvalidDataException("PNG format unavailable");
                if (source.CanSeek) source.Position = 0;
                using (var memory = new MemoryStream()) {
                    byte[] buffer = new byte[32768]; int count;
                    while ((count = source.Read(buffer, 0, buffer.Length)) > 0) {
                        if (memory.Length + count > Frame.MaxImage) throw new InvalidDataException("Image too large");
                        memory.Write(buffer, 0, count);
                    }
                    bytes = memory.ToArray();
                }
            }
            Frame frame = Frame.New(2, bytes); frame.ValidateImage(); return frame;
        }

        static bool ZeroMarker(IDataObject data, string name) {
            if (!data.GetDataPresent(name)) return false;
            object value = data.GetData(name);
            var stream = value as Stream;
            if (stream != null) { if (stream.CanSeek) stream.Position = 0; return stream.ReadByte() == 0; }
            var bytes = value as byte[];
            return bytes != null && bytes.Length > 0 && bytes[0] == 0;
        }

        protected override void Dispose(bool disposing) {
            if (disposing) { RemoveClipboardFormatListener(Handle); retry.Dispose(); }
            base.Dispose(disposing);
        }
    }
}
