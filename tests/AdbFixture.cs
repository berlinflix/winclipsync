using System;

static class AdbFixture {
    public static int Main(string[] arguments) {
        string serial = Environment.GetEnvironmentVariable("WINCLIPSYNC_TEST_USB_SERIAL");
        if (arguments.Length == 2 && arguments[0] == "-d" && arguments[1] == "get-serialno") {
            if (serial == null) return 1;
            Console.WriteLine(serial);
            return 0;
        }
        if (arguments.Length == 1 && arguments[0] == "devices") {
            Console.WriteLine("List of devices attached\nemulator-5580\tdevice\nadb-test._adb-tls-connect._tcp\tdevice");
            if (serial != null) Console.WriteLine(serial + "\tdevice");
            return 0;
        }
        return 2;
    }
}
