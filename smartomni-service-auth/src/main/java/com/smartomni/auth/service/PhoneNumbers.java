package com.smartomni.auth.service;

/** Customer phone numbers are stored in E.164 so a shop can search them; they are self-declared, never verified. */
public final class PhoneNumbers {

    private PhoneNumbers() {
    }

    /** {@code 0901 234 567} and {@code 84901234567} become {@code +84901234567}; anything unrecognised is only trimmed. */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String compact = raw.replaceAll("[\\s.()-]", "");
        if (compact.startsWith("00")) {
            compact = "+" + compact.substring(2);
        } else if (compact.matches("0\\d{9}")) {
            compact = "+84" + compact.substring(1);
        } else if (compact.matches("84\\d{9}")) {
            compact = "+" + compact;
        }
        return compact.matches("\\+\\d{8,15}") ? compact : raw.trim();
    }
}
