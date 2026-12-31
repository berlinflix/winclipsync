using System;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;

namespace WinClipSync {
    public static class Startup {
        static object Open(string path) {
            object shell = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell", true));
            try { return shell.GetType().InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, shell, new object[] { path }); }
            finally { Marshal.FinalReleaseComObject(shell); }
        }

        public static bool Enabled(string path, string executable) {
            if (!File.Exists(path)) return false;
            object shortcut = Open(path);
            try {
                Type type = shortcut.GetType();
                return String.Equals((string)type.InvokeMember("TargetPath", BindingFlags.GetProperty, null, shortcut, null), executable, StringComparison.OrdinalIgnoreCase)
                    && String.IsNullOrEmpty((string)type.InvokeMember("Arguments", BindingFlags.GetProperty, null, shortcut, null))
                    && String.Equals((string)type.InvokeMember("WorkingDirectory", BindingFlags.GetProperty, null, shortcut, null), Path.GetDirectoryName(executable), StringComparison.OrdinalIgnoreCase);
            } finally { Marshal.FinalReleaseComObject(shortcut); }
        }

        public static void SetEnabled(string path, string executable, bool enabled) {
            if (!Path.IsPathRooted(path)) throw new IOException("Windows user startup folder is unavailable.");
            if (!enabled) { File.Delete(path); return; }
            if (!Path.IsPathRooted(executable) || !File.Exists(executable)) throw new IOException("WinClipSync executable is missing.");
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            object shortcut = Open(path);
            try {
                Type type = shortcut.GetType();
                type.InvokeMember("TargetPath", BindingFlags.SetProperty, null, shortcut, new object[] { executable });
                type.InvokeMember("Arguments", BindingFlags.SetProperty, null, shortcut, new object[] { "" });
                type.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, shortcut, new object[] { Path.GetDirectoryName(executable) });
                type.InvokeMember("Save", BindingFlags.InvokeMethod, null, shortcut, null);
            } finally { Marshal.FinalReleaseComObject(shortcut); }
            if (!Enabled(path, executable)) throw new IOException("Windows startup shortcut could not be verified.");
        }
    }
}
