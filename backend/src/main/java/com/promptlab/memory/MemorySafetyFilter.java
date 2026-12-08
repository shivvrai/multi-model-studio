package com.promptlab.memory;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Protects secrets and credentials from ever being stored in user_memories (passwords, OTPs, CVVs, Luhn card
 * numbers, and bank account numbers), masks PAN/Aadhaar leaving only the last 4 chars, and flags sensitive
 * HEALTH / personal-belief categories that require explicit confirmation.
 */
public final class MemorySafetyFilter {
    private static final Pattern PASSWORD = Pattern.compile("(?i)\\b(password|passwd|pwd|passcode|mpin|pin\\s*(is|:|=))\\b");
    private static final Pattern OTP = Pattern.compile("(?i)\\b(otp|one[-\\s]?time[-\\s]?password|verification\\s+code)\\b");
    private static final Pattern CVV = Pattern.compile("(?i)\\b(cvv|cvc|security\\s+code)\\b");
    private static final Pattern BANK_ACCOUNT = Pattern.compile(
            "(?i)\\b(?:bank\\s+)?(?:account|a/?c|acct)\\s*(?:no\\.?|number|#)?\\s*(?:is|:|=|-)?\\s*\\d{9,18}\\b");
    private static final Pattern CARD_CANDIDATE = Pattern.compile("(?:\\b|\\D)((?:\\d[ -]?){13,19})(?:\\b|\\D)");
    private static final Pattern PAN = Pattern.compile("\\b([A-Z]{5}[0-9]{4}[A-Z])\\b");
    private static final Pattern AADHAAR = Pattern.compile("\\b(\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4})\\b");

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "health_notes", "religion", "politics", "sexuality", "caste"
    );

    private MemorySafetyFilter() {}

    public static boolean containsSecret(String text) {
        if (text == null || text.isBlank()) return false;
        if (PASSWORD.matcher(text).find()
                || OTP.matcher(text).find()
                || CVV.matcher(text).find()
                || BANK_ACCOUNT.matcher(text).find()) {
            return true;
        }
        Matcher m = CARD_CANDIDATE.matcher(text);
        while (m.find()) {
            String digits = m.group(1).replaceAll("[\\s-]", "");
            if (digits.length() >= 13 && digits.length() <= 19 && passesLuhn(digits)) {
                return true;
            }
        }
        return false;
    }

    public static String maskSensitiveIds(String text) {
        if (text == null || text.isBlank()) return text;
        String out = PAN.matcher(text).replaceAll(mr -> {
            String p = mr.group(1);
            return "XXXXXX" + p.substring(p.length() - 4);
        });
        out = AADHAAR.matcher(out).replaceAll(mr -> {
            String d = mr.group(1).replaceAll("[\\s-]", "");
            if (d.length() != 12) return mr.group(1);
            return "XXXXXXXX" + d.substring(8);
        });
        return out;
    }

    public static boolean isSensitiveCategory(String type, String key, String text) {
        if ("HEALTH".equalsIgnoreCase(type)) return true;
        if (key != null && SENSITIVE_KEYS.contains(key.toLowerCase(Locale.ROOT))) return true;
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.matches(".*\\b(allergic|allergy|asthma|diabetes|diagnos(?:ed|is)|medication|prescribed|depression|anxiety|therapy|religion|hindu|muslim|christian|sikh|buddhist|political|vote\\s+for|caste|gay|lesbian|bisexual|queer)\\b.*");
    }

    private static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (n < 0 || n > 9) return false;
            if (alt) {
                n *= 2;
                if (n > 9) n -= 9;
            }
            sum += n;
            alt = !alt;
        }
        return sum % 10 == 0;
    }
}
