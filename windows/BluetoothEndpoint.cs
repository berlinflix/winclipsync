using System;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;

namespace WinClipSync {
    public sealed class BluetoothEndpoint : EndPoint {
        public static readonly Guid Service = new Guid("df7ed81a-07c9-4ac6-9b74-753a242f1049");
        readonly ulong address;
        public BluetoothEndpoint(string mac) { address = Convert.ToUInt64(mac.Replace(":", ""), 16); }

        [StructLayout(LayoutKind.Sequential)]
        struct DeviceSearch {
            public int Size, Authenticated, Remembered, Unknown, Connected, Inquiry;
            public byte Timeout;
            public IntPtr Radio;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct DeviceInfo {
            public int Size;
            public ulong Address;
            public int Class, Connected, Remembered, Authenticated;
            public ulong LastSeenLow, LastSeenHigh, LastUsedLow, LastUsedHigh;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 248)] public string Name;
        }

        [DllImport("bthprops.cpl"), DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        static extern IntPtr BluetoothFindFirstDevice(ref DeviceSearch search, ref DeviceInfo device);
        [DllImport("bthprops.cpl"), DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        static extern bool BluetoothFindNextDevice(IntPtr search, ref DeviceInfo device);
        [DllImport("bthprops.cpl"), DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
        static extern bool BluetoothFindDeviceClose(IntPtr search);

        internal bool HasSystemBond() {
            var search = new DeviceSearch { Size = Marshal.SizeOf(typeof(DeviceSearch)), Authenticated = 1 };
            var device = new DeviceInfo { Size = Marshal.SizeOf(typeof(DeviceInfo)) };
            IntPtr handle = BluetoothFindFirstDevice(ref search, ref device);
            if (handle == IntPtr.Zero) return false;
            try {
                do { if (device.Address == address && device.Authenticated != 0) return true; }
                while (BluetoothFindNextDevice(handle, ref device));
                return false;
            } finally { BluetoothFindDeviceClose(handle); }
        }

        public override AddressFamily AddressFamily { get { return (AddressFamily)32; } }
        public override SocketAddress Serialize() {
            var socketAddress = new SocketAddress(AddressFamily, 30);
            byte[] bytes = BitConverter.GetBytes(address);
            for (int index = 0; index < 6; index++) socketAddress[index + 2] = bytes[index];
            bytes = Service.ToByteArray();
            for (int index = 0; index < bytes.Length; index++) socketAddress[index + 10] = bytes[index];
            return socketAddress;
        }
        public override EndPoint Create(SocketAddress address) { return this; }
    }
}
