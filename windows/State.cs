using System;
using System.Collections.Generic;
using System.IO;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Security.Principal;
using System.Text;
using System.Web.Script.Serialization;

namespace WinClipSync {
    public sealed class Device {
        public string Id;
        public string Secret;
        public string Serial;
        public string Bluetooth;
    }

    public sealed class SavedState {
        public string Certificate;
        public List<Device> Devices = new List<Device>();
    }

    public sealed class State {
        public static readonly string Folder = ProfileFolder();
        public readonly SavedState Saved;
        public readonly X509Certificate2 Certificate;
        readonly string path;
        readonly object gate = new object();

        static string ProfileFolder() {
            string profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile, Environment.SpecialFolderOption.DoNotVerify);
            if (String.IsNullOrWhiteSpace(profile) || !Path.IsPathRooted(profile)) throw new IOException("Windows user profile is unavailable for protected WinClipSync state.");
            return Path.Combine(Path.GetFullPath(profile), ".winclipsync");
        }

        public State(string directory) {
            if (String.Equals(Path.GetFullPath(directory).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar), Folder, StringComparison.OrdinalIgnoreCase)) {
                if (Directory.Exists(directory) && (File.GetAttributes(directory) & FileAttributes.ReparsePoint) != 0) throw new IOException("WinClipSync's protected state folder cannot be a link.");
                var security = new DirectorySecurity();
                security.SetAccessRuleProtection(true, false);
                using (WindowsIdentity identity = WindowsIdentity.GetCurrent()) {
                    security.SetOwner(identity.User);
                    security.AddAccessRule(new FileSystemAccessRule(identity.User, FileSystemRights.FullControl, InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
                }
                Directory.CreateDirectory(directory, security);
                Directory.SetAccessControl(directory, security);
            } else Directory.CreateDirectory(directory);
            path = Path.Combine(directory, "identity.bin");
            if (File.Exists(path)) {
                byte[] plain = ProtectedData.Unprotect(File.ReadAllBytes(path), null, DataProtectionScope.CurrentUser);
                Saved = new JavaScriptSerializer().Deserialize<SavedState>(Encoding.UTF8.GetString(plain));
                Array.Clear(plain, 0, plain.Length);
            } else {
                using (var rsa = new RSACng(2048)) {
                    var request = new CertificateRequest("CN=WinClipSync local device", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                    request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, true));
                    var usages = new OidCollection();
                    usages.Add(new Oid("1.3.6.1.5.5.7.3.1"));
                    request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(usages, true));
                    using (var certificate = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(5))) {
                        Saved = new SavedState { Certificate = Convert.ToBase64String(certificate.Export(X509ContentType.Pfx)) };
                    }
                }
                Save();
            }
            if (Saved == null || Saved.Devices == null || Saved.Devices.Count > 8) throw new InvalidDataException("Invalid device store");
            Certificate = new X509Certificate2(Convert.FromBase64String(Saved.Certificate), "", X509KeyStorageFlags.UserKeySet);
            if (!Certificate.HasPrivateKey || Certificate.NotAfter.ToUniversalTime() <= DateTime.UtcNow) throw new InvalidDataException("PC identity expired; remove pairing and set up again");
        }

        public static byte[] Random(int count) {
            byte[] bytes = new byte[count];
            using (var random = RandomNumberGenerator.Create()) random.GetBytes(bytes);
            return bytes;
        }

        public static string Hex(byte[] bytes) { return BitConverter.ToString(bytes).Replace("-", "").ToLowerInvariant(); }

        public string Pin {
            get { using (var hash = SHA256.Create()) return Hex(hash.ComputeHash(Certificate.RawData)); }
        }

        public bool Authorized(string id, byte[] secret) {
            byte[] expected = new byte[32];
            bool found = false;
            lock (gate) {
                foreach (Device device in Saved.Devices) {
                    if (device.Id == id) { expected = Convert.FromBase64String(device.Secret); found = true; break; }
                }
            }
            return Equal(expected, secret) & found;
        }

        public static bool Equal(byte[] left, byte[] right) {
            if (left.Length != right.Length) return false;
            int difference = 0;
            for (int index = 0; index < left.Length; index++) difference |= left[index] ^ right[index];
            return difference == 0;
        }

        public Device[] Devices() { lock (gate) return Saved.Devices.ToArray(); }

        public void Add(Device device) {
            lock (gate) {
                Saved.Devices.RemoveAll(existing => existing.Serial == device.Serial);
                if (Saved.Devices.Count >= 8) throw new InvalidOperationException("Too many paired devices");
                Saved.Devices.Add(device);
                Save();
            }
        }

        public void RevokeAll() { lock (gate) { Saved.Devices.Clear(); Save(); } }

        public void Save() {
            byte[] plain = Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(Saved));
            byte[] encrypted = ProtectedData.Protect(plain, null, DataProtectionScope.CurrentUser);
            Array.Clear(plain, 0, plain.Length);
            string temporary = path + ".new";
            File.WriteAllBytes(temporary, encrypted);
            if (File.Exists(path)) File.Replace(temporary, path, null);
            else File.Move(temporary, path);
        }
    }
}
