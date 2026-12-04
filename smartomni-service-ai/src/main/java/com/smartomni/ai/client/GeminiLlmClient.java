package com.smartomni.ai.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartomni.ai.config.GeminiProperties;
import com.smartomni.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP client for Google Gemini REST API ({@code generateContent}).
 * Passes the API key strictly via the {@code x-goog-api-key} header (never in URLs or logs).
 */
@Slf4j
@Component
public class GeminiLlmClient {

    private final GeminiProperties properties;
    private final WebClient webClient;

    @Autowired
    public GeminiLlmClient(GeminiProperties properties, WebClient.Builder webClientBuilder) {
        this(properties, webClientBuilder.build());
    }

    GeminiLlmClient(GeminiProperties properties, WebClient webClient) {
        this.properties = properties;
        this.webClient = webClient;
    }

    public String getModelName() {
        return StringUtils.hasText(properties.getModel()) ? properties.getModel().trim() : "gemini-3.5-flash-lite";
    }

    public String generateReply(String systemInstruction, List<ChatTurn> history, String userPrompt) {
        return generateReply(systemInstruction, history, userPrompt, null);
    }

    /**
     * Same as {@link #generateReply(String, List, String)} with per-call generation settings.
     * A {@code null} options (or null fields) falls back to the configured temperature / max output tokens.
     */
    public String generateReply(String systemInstruction, List<ChatTurn> history, String userPrompt, GenerationOptions options) {
        if (!StringUtils.hasText(properties.getApiKey())) {
            throw new BusinessException(
                    "Chưa cấu hình GEMINI_API_KEY trên hệ thống.",
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_LLM_NOT_CONFIGURED"
            );
        }

        String baseUrl = properties.getBaseUrl().replaceAll("/+$", "");
        String model = getModelName();
        String url = baseUrl + "/v1beta/models/" + model + ":generateContent";

        Map<String, Object> body = buildRequestBody(systemInstruction, history, userPrompt, options);

        try {
            JsonNode response = webClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("x-goog-api-key", properties.getApiKey().trim())
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(Duration.ofSeconds(Math.max(5, properties.getTimeoutSeconds())));

            String text = extractText(response);
            if (!StringUtils.hasText(text)) {
                throw new BusinessException(
                        "AI Advisor không nhận được phản hồi hợp lệ từ Gemini. Vui lòng thử lại.",
                        HttpStatus.BAD_GATEWAY,
                        "AI_LLM_EMPTY_RESPONSE"
                );
            }
            return text.trim();
        } catch (BusinessException ex) {
            throw ex;
        } catch (WebClientResponseException ex) {
            int code = ex.getStatusCode().value();
            log.warn("Gemini API returned HTTP {} for model {}", code, model);
            if (code == 429) {
                throw new BusinessException(
                        "AI Advisor tạm thời quá tải hạn mức Gemini. Vui lòng thử lại sau ít phút.",
                        HttpStatus.TOO_MANY_REQUESTS,
                        "AI_LLM_RATE_LIMITED"
                );
            }
            if (code == 401 || code == 403) {
                throw new BusinessException(
                        "Khóa API Gemini không hợp lệ hoặc không có quyền truy cập mô hình " + model + ".",
                        HttpStatus.BAD_GATEWAY,
                        "AI_LLM_AUTH_ERROR"
                );
            }
            throw new BusinessException(
                    "AI Advisor tạm thời không thể kết nối tới Gemini (HTTP " + code + "). Vui lòng thử lại sau.",
                    HttpStatus.BAD_GATEWAY,
                    "AI_LLM_UNAVAILABLE"
            );
        } catch (Exception ex) {
            log.warn("Gemini API call failed for model {}: {}", model, ex.getClass().getSimpleName());
            throw new BusinessException(
                    "Không thể kết nối AI Advisor lúc này. Vui lòng thử lại sau.",
                    HttpStatus.BAD_GATEWAY,
                    "AI_LLM_UNAVAILABLE"
            );
        }
    }

    Map<String, Object> buildRequestBody(String systemInstruction, List<ChatTurn> history, String userPrompt,
                                         GenerationOptions options) {
        Map<String, Object> payload = new LinkedHashMap<>();

        if (StringUtils.hasText(systemInstruction)) {
            payload.put("systemInstruction", Map.of(
                    "parts", List.of(Map.of("text", systemInstruction))
            ));
        }

        List<Map<String, Object>> contents = new ArrayList<>();
        if (history != null) {
            for (ChatTurn turn : history) {
                if (turn == null || !StringUtils.hasText(turn.content())) {
                    continue;
                }
                String geminiRole = "assistant".equalsIgnoreCase(turn.role()) || "model".equalsIgnoreCase(turn.role())
                        ? "model"
                        : "user";
                contents.add(Map.of(
                        "role", geminiRole,
                        "parts", List.of(Map.of("text", turn.content()))
                ));
            }
        }
        contents.add(Map.of(
                "role", "user",
                "parts", List.of(Map.of("text", userPrompt))
        ));
        payload.put("contents", contents);

        Map<String, Object> generationConfig = new LinkedHashMap<>();
        generationConfig.put("temperature",
                options != null && options.temperature() != null ? options.temperature() : properties.getTemperature());
        generationConfig.put("maxOutputTokens",
                options != null && options.maxOutputTokens() != null ? options.maxOutputTokens() : properties.getMaxOutputTokens());
        if (options != null && StringUtils.hasText(options.responseMimeType())) {
            generationConfig.put("responseMimeType", options.responseMimeType());
        }
        if (options != null && options.responseSchema() != null) {
            generationConfig.put("responseSchema", options.responseSchema());
        }
        payload.put("generationConfig", generationConfig);
        return payload;
    }

    private String extractText(JsonNode root) {
        if (root == null) {
            return null;
        }
        JsonNode candidates = root.path("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            return null;
        }
        JsonNode parts = candidates.get(0).path("content").path("parts");
        if (!parts.isArray() || parts.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode part : parts) {
            String t = part.path("text").asText(null);
            if (t != null) {
                sb.append(t);
            }
        }
        return sb.toString();
    }

    public record ChatTurn(String role, String content) {}

    /**
     * Per-call overrides for {@code generationConfig}. Null fields keep the configured defaults;
     * {@code responseMimeType} / {@code responseSchema} are sent only when set (e.g. JSON mode).
     */
    public record GenerationOptions(Double temperature,
                                    Integer maxOutputTokens,
                                    String responseMimeType,
                                    Map<String, Object> responseSchema) {}
}
