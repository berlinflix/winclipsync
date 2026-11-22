package com.uniecosystem;

import java.util.Locale;
import java.util.regex.Pattern;

public final class Privacy {
    private static final Pattern LABELLED = Pattern.compile("(?i)\\b(?:password|passwd|pwd|otp|verification[ _-]?code|security[ _-]?code|access[ _-]?token|refresh[ _-]?token|api[ _-]?key|client[ _-]?secret|cvv|cvc|iban|account[ _-]?number|aadhaar|aadhar)\\s*[:=]\\s*\\S+");
    private static final Pattern TOKEN = Pattern.compile("(?:\\b(?:AKIA|ASIA)[A-Z0-9]{16}\\b|\\b(?:gh[pousr]_|github_pat_|sk-(?:proj-)?)[A-Za-z0-9_-]{16,}|\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+|-----BEGIN [A-Z ]*PRIVATE KEY-----)");
    private static final Pattern QUERY_SECRET = Pattern.compile("(?i)[?&](?:token|access_token|refresh_token|secret|password|api_key|code)=[^&#\\s]+");
    private static final Pattern OTP = Pattern.compile("[0-9]{4,8}");

    public static boolean blockedSource(String source) {
        if (source == null) return false;
        String lower = source.toLowerCase(Locale.ROOT);
        for (String name : new String[] { "keepass", "bitwarden", "1password", "onepassword", "lastpass", "dashlane", "enpass", "protonpass", "authy", "authenticator" }) {
            if (lower.contains(name)) return true;
        }
        return false;
    }

    public static boolean blockedText(String text) {
        if (text == null || text.isEmpty()) return true;
        String trimmed = text.trim();
        if (LABELLED.matcher(text).find() || TOKEN.matcher(text).find() || QUERY_SECRET.matcher(text).find() || OTP.matcher(trimmed).matches()) return true;
        if (trimmed.length() >= 8 && trimmed.length() <= 128 && !trimmed.contains("://")) {
            boolean lower = false, upper = false, digit = false, symbol = false, whitespace = false;
            for (int index = 0; index < trimmed.length(); index++) {
                char value = trimmed.charAt(index);
                lower |= Character.isLowerCase(value);
                upper |= Character.isUpperCase(value);
                digit |= Character.isDigit(value);
                whitespace |= Character.isWhitespace(value);
                symbol |= !Character.isLetterOrDigit(value) && !Character.isWhitespace(value);
            }
            if (!whitespace && (lower ? 1 : 0) + (upper ? 1 : 0) + (digit ? 1 : 0) + (symbol ? 1 : 0) >= 3) return true;
        }
        return false;
    }
}
