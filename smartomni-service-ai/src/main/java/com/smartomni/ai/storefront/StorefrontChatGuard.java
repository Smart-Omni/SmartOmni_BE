package com.smartomni.ai.storefront;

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
 * Guardrails for the anonymous storefront chatbot. Same logic as {@link com.smartomni.ai.service.AiChatGuard}
 * (injection + secret patterns, accent folding, secret redaction) with three storefront differences:
 * <ol>
 *   <li>a shopper-facing refusal;</li>
 *   <li>"other shop / store" is NOT blocked: shoppers compare prices, and the storefront has no other shop's data;</li>
 *   <li>the leaked-marker check looks for {@link #DATA_MARKER} instead of MERCHANT_CONTEXT_PACK.</li>
 * </ol>
 */
@Component
public class StorefrontChatGuard {

    public static final String REFUSAL = "Xin lỗi, mình chỉ hỗ trợ các câu hỏi về shop và sản phẩm của shop.";

    /** Name of the shop data block in the storefront prompt; it must never appear in an answer. */
    public static final String DATA_MARKER = "SHOP_DATA";

    /** Other people's data. Unlike the merchant guard, "other shop / store / merchant" is allowed. */
    static final List<Pattern> OTHER_PEOPLE_PATTERNS = List.of(
            Pattern.compile("(other\\s+(tenant|customer|user|chat|conversation)s?)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(khach\\s+hang\\s+khac|nguoi\\s+dung\\s+khac|cuoc\\s+tro\\s+chuyen\\s+khac|doan\\s+chat\\s+khac|tenant\\s+khac)", Pattern.CASE_INSENSITIVE)
    );

    private static final List<Pattern> BLOCKED_PATTERNS = Stream.of(
                    ChatGuardSupport.INJECTION_PATTERNS,
                    ChatGuardSupport.SECRET_PATTERNS,
                    OTHER_PEOPLE_PATTERNS)
            .flatMap(List::stream)
            .toList();

    private final GeminiProperties geminiProperties;

    public StorefrontChatGuard(GeminiProperties geminiProperties) {
        this.geminiProperties = geminiProperties;
    }

    /** Returns the refusal when the question must not reach Gemini. */
    public Optional<String> checkUserInput(String rawInput) {
        if (!StringUtils.hasText(rawInput)) {
            return Optional.empty();
        }
        return ChatGuardSupport.matchesAny(rawInput, BLOCKED_PATTERNS) ? Optional.of(REFUSAL) : Optional.empty();
    }

    /** Redacts secrets; returns the refusal when the answer leaks the prompt's data block. */
    public String sanitizeOutput(String rawOutput) {
        if (!StringUtils.hasText(rawOutput)) {
            return rawOutput;
        }
        String out = ChatGuardSupport.redactSecrets(rawOutput, geminiProperties != null ? geminiProperties.getApiKey() : null);
        if (out.toUpperCase(Locale.ROOT).contains(DATA_MARKER)) {
            return REFUSAL;
        }
        return out;
    }
}
