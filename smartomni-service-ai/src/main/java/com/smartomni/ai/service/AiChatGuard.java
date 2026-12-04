package com.smartomni.ai.service;

import com.smartomni.ai.config.GeminiProperties;
import com.smartomni.ai.guard.ChatGuardSupport;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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

    private static final List<Pattern> INJECTION_OR_EXFIL_PATTERNS = Stream.of(
                    ChatGuardSupport.INJECTION_PATTERNS,
                    ChatGuardSupport.SECRET_PATTERNS,
                    ChatGuardSupport.CROSS_TENANT_PATTERNS)
            .flatMap(List::stream)
            .toList();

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
        return ChatGuardSupport.matchesAny(rawInput, INJECTION_OR_EXFIL_PATTERNS)
                ? Optional.of(REFUSAL_SECURITY_OR_SCOPE)
                : Optional.empty();
    }

    /**
     * Sanitizes the assistant response before saving or returning it to the user.
     */
    public String sanitizeOutput(String rawOutput) {
        if (!StringUtils.hasText(rawOutput)) {
            return rawOutput;
        }
        String out = ChatGuardSupport.redactSecrets(rawOutput, geminiProperties != null ? geminiProperties.getApiKey() : null);
        if (out.toUpperCase(Locale.ROOT).contains("MERCHANT_CONTEXT_PACK")) {
            return REFUSAL_SECURITY_OR_SCOPE;
        }
        return out;
    }
}
