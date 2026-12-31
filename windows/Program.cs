using System;
using System.Collections.Specialized;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace WinClipSync {
    public static class Program {
        [DllImport("user32.dll")] public static extern uint GetClipboardSequenceNumber();
        [DllImport("user32.dll")] static extern IntPtr OpenInputDesktop(uint flags, bool inherit, uint access);
        [DllImport("user32.dll")] static extern bool CloseDesktop(IntPtr desktop);

        public static bool DesktopLocked() {
            IntPtr desktop = OpenInputDesktop(0, false, 0x0100);
            if (desktop == IntPtr.Zero) return true;
            CloseDesktop(desktop);
            return false;
        }

        [STAThread] public static void Main() {
            bool first;
            using (var mutex = new Mutex(true, "Local\\WinClipSync-" + Environment.UserName, out first)) {
                if (!first) return;
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                try { Application.Run(new Tray()); }
                catch (Exception failure) { MessageBox.Show("WinClipSync could not start. " + failure.Message, "WinClipSync", MessageBoxButtons.OK, MessageBoxIcon.Error); }
            }
        }
    }

    public sealed class Tray : ApplicationContext {
        readonly Control dispatcher = new Control();
        readonly NotifyIcon tray;
        readonly Icon icon;
        readonly State state;
        readonly Receiver receiver;
        readonly ClipboardWatch watch;
        readonly ToolStripMenuItem info = new ToolStripMenuItem("Ready");
        readonly ToolStripMenuItem pause = new ToolStripMenuItem("Pause");
        readonly ToolStripMenuItem startup = new ToolStripMenuItem("Start at Windows sign-in");
        readonly string imageFolder = Path.Combine(State.Folder, "clipboard");
        readonly string startupPath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Startup, Environment.SpecialFolderOption.DoNotVerify), "WinClipSync.lnk");
        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

        public Tray() {
            IntPtr handle = dispatcher.Handle;
            state = new State(State.Folder);
            receiver = new Receiver(state, Publish, Status);
            receiver.Locked = Program.DesktopLocked();
            var menu = new ContextMenuStrip();
            info.Enabled = false;
            menu.Items.Add(info);
            menu.Items.Add("Pair USB device", null, delegate { Pair(); });
            menu.Items.Add("Pair Android devices", null, delegate {
                if (MessageBox.Show("On both Android devices, open WinClipSync and tap Allow setup for 60 seconds, then choose OK here.\n\nBoth must already be paired with this PC and connected to it over Wi-Fi or Bluetooth. No cable is needed. This links them for direct clipboard transfer, even with the PC off.", "WinClipSync Android pairing", MessageBoxButtons.OKCancel) != DialogResult.OK) return;
                Work(delegate {
                    receiver.PairAndroidPeers();
                    Status("Android peer pairing saved");
                    dispatcher.BeginInvoke((Action)delegate { MessageBox.Show("Android peer pairing saved. Keep background sync enabled on both devices. For Bluetooth fallback, pair the Android devices in Android Bluetooth settings and confirm matching codes.\n\nThe clipboard helper still needs trusted USB recovery after an Android reboot.", "WinClipSync"); });
                });
            });
            menu.Items.Add("Restart Android clipboard helper", null, delegate { Work(delegate { Usb.StartHelper(state); Status("Helper started; check Android's WinClipSync notification"); }); });
            pause.Click += delegate { receiver.Paused = !receiver.Paused; pause.Checked = receiver.Paused; Status(receiver.Paused ? "Paused" : "Ready"); };
            menu.Items.Add(pause);
            try { startup.Checked = Startup.Enabled(startupPath, Application.ExecutablePath); }
            catch (Exception) { startup.Text = "Windows startup needs attention"; }
            startup.Click += delegate {
                bool enabled = !startup.Checked;
                Work(delegate {
                    Startup.SetEnabled(startupPath, Application.ExecutablePath, enabled);
                    using (RegistryKey key = Registry.CurrentUser.OpenSubKey(RunKey, true)) if (key != null) key.DeleteValue("WinClipSync", false);
                    dispatcher.BeginInvoke((Action)delegate { startup.Checked = enabled; startup.Text = "Start at Windows sign-in"; });
                    Status(enabled ? "Windows startup enabled" : "Windows startup disabled");
                });
            };
            menu.Items.Add(startup);
            menu.Items.Add("Forget all devices", null, delegate {
                if (MessageBox.Show("Remove all paired devices from this PC?", "WinClipSync", MessageBoxButtons.OKCancel) != DialogResult.OK) return;
                state.RevokeAll(); receiver.Disconnect(); Status("All devices removed");
            });
            menu.Items.Add("Exit", null, delegate { ExitThread(); });
            icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            tray = new NotifyIcon { Icon = icon ?? SystemIcons.Application, Text = "WinClipSync", Visible = true, ContextMenuStrip = menu };
            SystemEvents.SessionSwitch += OnSessionSwitch;
            NetworkChange.NetworkAddressChanged += OnNetworkChanged;
            receiver.Start(IPAddress.Any, 42173);
            watch = new ClipboardWatch(receiver, Status);
            Status(state.Devices().Length == 0 ? "Pair your Android device over USB" : "Ready");
        }

        void OnNetworkChanged(object sender, EventArgs args) {
            ThreadPool.QueueUserWorkItem(delegate { receiver.NetworkChanged(); });
        }

        void OnSessionSwitch(object sender, SessionSwitchEventArgs args) {
            if (args.Reason == SessionSwitchReason.SessionLock || args.Reason == SessionSwitchReason.SessionLogoff) receiver.Locked = true;
            if (args.Reason == SessionSwitchReason.SessionUnlock) receiver.Locked = false;
        }

        void Status(string text) {
            if (dispatcher.IsDisposed) return;
            try { dispatcher.BeginInvoke((Action)delegate { info.Text = text; tray.Text = text.Length > 63 ? text.Substring(0, 63) : text; }); }
            catch (InvalidOperationException) { }
        }

        void Work(Action action) {
            Status("Working...");
            ThreadPool.QueueUserWorkItem(delegate {
                try { action(); }
                catch (Exception failure) {
                    Status("Setup needs attention");
                    if (!dispatcher.IsDisposed) dispatcher.BeginInvoke((Action)delegate { MessageBox.Show(failure.Message, "WinClipSync", MessageBoxButtons.OK, MessageBoxIcon.Information); });
                }
            });
        }

        void Pair() {
            if (MessageBox.Show("Connect one Android device over USB. In WinClipSync on Android, tap Allow setup, then choose OK here.\n\nOnly authorize this trusted PC for USB debugging.", "WinClipSync setup", MessageBoxButtons.OKCancel) != DialogResult.OK) return;
            Work(delegate {
                Device device = Usb.Pair(state);
                receiver.Disconnect();
                receiver.RefreshBluetooth();
                dispatcher.BeginInvoke((Action)delegate {
                    MessageBox.Show("Paired. On Android, tap Enable background sync. Then choose Restart Android clipboard helper from this tray menu.\n\nYou can close the Android screen after that. Restart the helper over USB after each Android reboot.\n\nFor Bluetooth fallback, also pair these devices in Windows Bluetooth settings." + (String.IsNullOrEmpty(device.Bluetooth) ? "\nAndroid did not expose its Bluetooth address; fallback needs device verification." : ""), "WinClipSync");
                });
                Status("Paired; enable background sync on Android");
            });
        }

        bool Publish(Frame frame, long accepted, uint sequence) {
            if (dispatcher.IsDisposed) return false;
            return (bool)dispatcher.Invoke((Func<bool>)delegate {
                if (frame.Lifetime <= 0 || receiver.Paused || receiver.Locked || accepted != receiver.Latest || sequence != Program.GetClipboardSequenceNumber()) return false;
                string staged = null;
                bool published = false;
                try {
                    var data = new DataObject();
                    Bitmap bitmap = null;
                    try {
                        if (frame.Kind == 1) {
                            string text = Frame.Text(frame.Bytes);
                            if (Privacy.BlockedText(text)) return false;
                            data.SetText(text, TextDataFormat.UnicodeText);
                        }
                        else {
                            frame.ValidateImage();
                            using (var memory = new MemoryStream(frame.Bytes))
                            using (Image decoded = Image.FromStream(memory, true, true)) {
                                if (decoded.Width > 16384 || decoded.Height > 16384 || (long)decoded.Width * decoded.Height > 32000000) throw new InvalidDataException("Image too large");
                                bitmap = new Bitmap(decoded);
                            }
                            Directory.CreateDirectory(imageFolder);
                            string file = Path.Combine(imageFolder, frame.Id + (frame.Kind == 2 ? ".png" : ".jpg"));
                            using (var output = new FileStream(file, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                                staged = file;
                                output.Write(frame.Bytes, 0, frame.Bytes.Length);
                            }
                            data.SetImage(bitmap);
                            data.SetFileDropList(new StringCollection { file });
                            if (frame.Kind == 2) data.SetData("PNG", false, new MemoryStream(frame.Bytes, false));
                        }
                        data.SetData("ExcludeClipboardContentFromMonitorProcessing", false, new MemoryStream(new byte[] { 0 }));
                        data.SetData("WinClipSyncOrigin", false, new MemoryStream(new byte[] { 1 }));
                        for (int attempt = 0; attempt < 5; attempt++) {
                            if (frame.Lifetime <= 0 || receiver.Paused || receiver.Locked || accepted != receiver.Latest || sequence != Program.GetClipboardSequenceNumber()) return false;
                            try {
                                Clipboard.SetDataObject(data, true);
                                published = true;
                                try { if (Directory.Exists(imageFolder)) foreach (string previous in Directory.GetFiles(imageFolder)) if (previous != staged) File.Delete(previous); }
                                catch (IOException) { } catch (UnauthorizedAccessException) { }
                                return true;
                            }
                            catch (ExternalException) { Thread.Sleep(40); }
                        }
                    } finally { if (bitmap != null) bitmap.Dispose(); }
                } catch (Exception failure) {
                    if (!(failure is InvalidDataException || failure is ArgumentException || failure is IOException || failure is ExternalException)) Status("Content could not be published");
                }
                finally {
                    if (!published && staged != null) try { File.Delete(staged); } catch (IOException) { } catch (UnauthorizedAccessException) { }
                }
                return false;
            });
        }

        protected override void ExitThreadCore() {
            SystemEvents.SessionSwitch -= OnSessionSwitch;
            NetworkChange.NetworkAddressChanged -= OnNetworkChanged;
            receiver.Dispose();
            watch.Dispose();
            state.Certificate.Dispose();
            tray.Visible = false;
            tray.Dispose();
            if (icon != null) icon.Dispose();
            dispatcher.Dispose();
            base.ExitThreadCore();
        }
    }
}
