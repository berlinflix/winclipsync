using System;
using System.Text.RegularExpressions;

namespace WinClipSync {
    public static class Privacy {
        static readonly Regex Labelled = new Regex(@"\b(?:password|passwd|pwd|otp|verification[ _-]?code|security[ _-]?code|access[ _-]?token|refresh[ _-]?token|api[ _-]?key|client[ _-]?secret|cvv|cvc|iban|account[ _-]?number|aadhaar|aadhar)\s*[:=]\s*\S+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(100));
        static readonly Regex Token = new Regex(@"(?:\b(?:AKIA|ASIA)[A-Z0-9]{16}\b|\b(?:gh[pousr]_|github_pat_|sk-(?:proj-)?)[A-Za-z0-9_-]{16,}|\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+|-----BEGIN [A-Z ]*PRIVATE KEY-----)", RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(100));
        static readonly Regex QuerySecret = new Regex(@"[?&](?:token|access_token|refresh_token|secret|password|api_key|code)=[^&#\s]+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(100));
        static readonly Regex Otp = new Regex(@"\A[0-9]{4,8}\z", RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(100));

        public static bool BlockedSource(string source) {
            if (source == null) return false;
            string lower = source.ToLowerInvariant();
            foreach (string name in new[] { "keepass", "bitwarden", "1password", "onepassword", "lastpass", "dashlane", "enpass", "protonpass", "authy", "authenticator" }) if (lower.Contains(name)) return true;
            return false;
        }

        public static bool BlockedText(string text) {
            if (String.IsNullOrEmpty(text)) return true;
            try {
                string trimmed = text.Trim();
                if (Labelled.IsMatch(text) || Token.IsMatch(text) || QuerySecret.IsMatch(text) || Otp.IsMatch(trimmed)) return true;
                if (trimmed.Length >= 8 && trimmed.Length <= 128 && !trimmed.Contains("://")) {
                    bool lower = false, upper = false, digit = false, symbol = false, whitespace = false;
                    foreach (char value in trimmed) {
                        lower |= Char.IsLower(value); upper |= Char.IsUpper(value); digit |= Char.IsDigit(value); whitespace |= Char.IsWhiteSpace(value);
                        symbol |= !Char.IsLetterOrDigit(value) && !Char.IsWhiteSpace(value);
                    }
                    if (!whitespace && (lower ? 1 : 0) + (upper ? 1 : 0) + (digit ? 1 : 0) + (symbol ? 1 : 0) >= 3) return true;
                }
                return false;
            } catch (RegexMatchTimeoutException) { return true; }
        }
    }
}
