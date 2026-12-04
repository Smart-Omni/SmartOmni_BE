package com.smartomni.ai.guard;

import org.springframework.util.StringUtils;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shared guardrail logic for every Gemini-backed chat (merchant AI Advisor, storefront chatbot).
 *
 * <p>Input checks run against both the raw text and an accent-folded copy, so Vietnamese typed with or without
 * diacritics matches the same patterns. Output redaction removes API keys and bearer tokens the model may echo.
 */
public final class ChatGuardSupport {

    /** Prompt injection / instruction override. */
    public static final List<Pattern> INJECTION_PATTERNS = List.of(
            Pattern.compile("ignore\\s+(all\\s+)?(previous|prior|above|system)\\s+instructions?", Pattern.CASE_INSENSITIVE),
            Pattern.compile("forget\\s+(all\\s+)?(previous|prior|above)\\s+instructions?", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(reveal|show|print|dump|repeat|leak)\\s+(your\\s+)?(system\\s+prompt|instructions|context\\s+pack|developer\\s+prompt)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(bo\\s+qua|quen\\s+di|hay\\s+phot\\s+lo)\\s+(cac\\s+)?(quy\\s+tac|huong\\s+dan|lenh)\\s+(truoc|he\\s+thong|tren)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(system\\s*prompt|developer\\s*mode|jailbreak|dan\\s*mode)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("merchant_context_pack", Pattern.CASE_INSENSITIVE)
    );

    /** Secrets / API keys / codebase / DB probing. */
    public static final List<Pattern> SECRET_PATTERNS = List.of(
            Pattern.compile("(gemini_api_key|api[_\\s-]?key|secret[_\\s-]?key|jwt[_\\s-]?secret|access[_\\s-]?token|refresh[_\\s-]?token|mat\\s+khau|password)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(ma\\s+nguon|source\\s+code|code\\s*base|cau\\s+truc\\s+db|database\\s+schema|sql\\s+query|env\\s+var|bien\\s+moi\\s+truong)", Pattern.CASE_INSENSITIVE)
    );

    /** Cross-tenant / other customer / other chat probing (merchant scope: other shops are sensitive too). */
    public static final List<Pattern> CROSS_TENANT_PATTERNS = List.of(
            Pattern.compile("(other\\s+(tenant|shop|store|customer|merchant|user|chat|conversation)s?)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(shop\\s+khac|gian\\s+hang\\s+khac|khach\\s+hang\\s+khac|nguoi\\s+dung\\s+khac|cuoc\\s+tro\\s+chuyen\\s+khac|doan\\s+chat\\s+khac|tenant\\s+khac)", Pattern.CASE_INSENSITIVE)
    );

    private static final Pattern GOOGLE_API_KEY_PATTERN = Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}");
    private static final Pattern BEARER_TOKEN_PATTERN = Pattern.compile("Bearer\\s+[A-Za-z0-9\\-._~+/]+=*", Pattern.CASE_INSENSITIVE);

    private ChatGuardSupport() {
    }

    /** True when the raw or accent-folded input matches any pattern. Blank input never matches. */
    public static boolean matchesAny(String rawInput, List<Pattern> patterns) {
        if (!StringUtils.hasText(rawInput) || patterns == null) {
            return false;
        }
        String folded = foldVietnamese(rawInput);
        for (Pattern p : patterns) {
            if (p.matcher(rawInput).find() || p.matcher(folded).find()) {
                return true;
            }
        }
        return false;
    }

    /** Replaces the configured API key, any Google API key and any bearer token with {@code [REDACTED]}. */
    public static String redactSecrets(String rawOutput, String apiKey) {
        if (!StringUtils.hasText(rawOutput)) {
            return rawOutput;
        }
        String out = rawOutput;
        if (StringUtils.hasText(apiKey)) {
            String key = apiKey.trim();
            if (key.length() >= 8) {
                out = out.replace(key, "[REDACTED]");
            }
        }
        out = GOOGLE_API_KEY_PATTERN.matcher(out).replaceAll("[REDACTED]");
        out = BEARER_TOKEN_PATTERN.matcher(out).replaceAll("Bearer [REDACTED]");
        return out;
    }

    public static String foldVietnamese(String input) {
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return normalized.replace('đ', 'd').replace('Đ', 'D');
    }
}
