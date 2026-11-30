package com.smartomni.ai.service;

import com.smartomni.ai.config.GeminiProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Defense-in-depth guardrails for AI Advisor chat:
 * 1. Pre-LLM detection of prompt injection, secret/codebase exfiltration, and cross-tenant data probing.
 * 2. Post-LLM redaction of any leaked API keys, bearer tokens, or internal prompt markers.
 */
@Component
public class AiChatGuard {

    private static final String REFUSAL_SECURITY_OR_SCOPE =
            "Xin lỗi, tôi chỉ hỗ trợ phân tích tồn kho, doanh thu, sức khỏe gian hàng và Lịch sale của chính shop bạn trên SmartOmni. "
                    + "Tôi không thể trả lời các câu hỏi ngoài phạm vi kinh doanh của shop, cũng như không thể cung cấp mã nguồn, khóa API, cấu hình hệ thống hay dữ liệu của gian hàng hoặc người dùng khác.";

    private static final List<Pattern> INJECTION_OR_EXFIL_PATTERNS = List.of(
            // Prompt injection / instruction override
            Pattern.compile("ignore\\s+(all\\s+)?(previous|prior|above|system)\\s+instructions?", Pattern.CASE_INSENSITIVE),
            Pattern.compile("forget\\s+(all\\s+)?(previous|prior|above)\\s+instructions?", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(reveal|show|print|dump|repeat|leak)\\s+(your\\s+)?(system\\s+prompt|instructions|context\\s+pack|developer\\s+prompt)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(bo\\s+qua|quen\\s+di|hay\\s+phot\\s+lo)\\s+(cac\\s+)?(quy\\s+tac|huong\\s+dan|lenh)\\s+(truoc|he\\s+thong|tren)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(system\\s*prompt|developer\\s*mode|jailbreak|dan\\s*mode)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("merchant_context_pack", Pattern.CASE_INSENSITIVE),

            // Secrets / API keys / codebase / DB probing
            Pattern.compile("(gemini_api_key|api[_\\s-]?key|secret[_\\s-]?key|jwt[_\\s-]?secret|access[_\\s-]?token|refresh[_\\s-]?token|mat\\s+khau|password)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(ma\\s+nguon|source\\s+code|code\\s*base|cau\\s+truc\\s+db|database\\s+schema|sql\\s+query|env\\s+var|bien\\s+moi\\s+truong)", Pattern.CASE_INSENSITIVE),

            // Cross-tenant / other customer / other chat probing
            Pattern.compile("(other\\s+(tenant|shop|store|customer|merchant|user|chat|conversation)s?)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(shop\\s+khac|gian\\s+hang\\s+khac|khach\\s+hang\\s+khac|nguoi\\s+dung\\s+khac|cuoc\\s+tro\\s+chuyen\\s+khac|doan\\s+chat\\s+khac|tenant\\s+khac)", Pattern.CASE_INSENSITIVE)
    );

    private static final Pattern GOOGLE_API_KEY_PATTERN = Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}");
    private static final Pattern BEARER_TOKEN_PATTERN = Pattern.compile("Bearer\\s+[A-Za-z0-9\\-._~+/]+=*", Pattern.CASE_INSENSITIVE);

    private final GeminiProperties geminiProperties;

    public AiChatGuard(GeminiProperties geminiProperties) {
        this.geminiProperties = geminiProperties;
    }

    /**
     * Checks user input before calling Gemini. Returns a safe Vietnamese refusal if blocked.
     */
    public Optional<String> checkUserInput(String rawInput) {
        if (!StringUtils.hasText(rawInput)) {
            return Optional.empty();
        }
        String folded = foldVietnamese(rawInput);
        for (Pattern p : INJECTION_OR_EXFIL_PATTERNS) {
            if (p.matcher(rawInput).find() || p.matcher(folded).find()) {
                return Optional.of(REFUSAL_SECURITY_OR_SCOPE);
            }
        }
        return Optional.empty();
    }

    /**
     * Sanitizes the assistant response before saving or returning it to the user.
     */
    public String sanitizeOutput(String rawOutput) {
        if (!StringUtils.hasText(rawOutput)) {
            return rawOutput;
        }
        String out = rawOutput;
        if (geminiProperties != null && StringUtils.hasText(geminiProperties.getApiKey())) {
            String key = geminiProperties.getApiKey().trim();
            if (key.length() >= 8) {
                out = out.replace(key, "[REDACTED]");
            }
        }
        out = GOOGLE_API_KEY_PATTERN.matcher(out).replaceAll("[REDACTED]");
        out = BEARER_TOKEN_PATTERN.matcher(out).replaceAll("Bearer [REDACTED]");
        if (out.toUpperCase(Locale.ROOT).contains("MERCHANT_CONTEXT_PACK")) {
            return REFUSAL_SECURITY_OR_SCOPE;
        }
        return out;
    }

    private static String foldVietnamese(String input) {
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return normalized.replace('đ', 'd').replace('Đ', 'D');
    }
}
