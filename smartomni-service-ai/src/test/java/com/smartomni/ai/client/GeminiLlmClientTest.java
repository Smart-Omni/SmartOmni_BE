package com.smartomni.ai.client;

import com.smartomni.ai.client.GeminiLlmClient.ChatTurn;
import com.smartomni.ai.config.GeminiProperties;
import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GeminiLlmClientTest {

    @Test
    void throws503WhenApiKeyIsBlank() {
        GeminiProperties props = new GeminiProperties();
        props.setApiKey("   ");
        GeminiLlmClient client = new GeminiLlmClient(props, WebClient.builder().build());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> client.generateReply("sys", List.of(), "SKU nào cần nhập?"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getHttpStatus());
        assertEquals("AI_LLM_NOT_CONFIGURED", ex.getErrorCode());
    }

    @Test
    void sendsApiKeyInHeaderAndParsesGeneratedReply() {
        GeminiProperties props = new GeminiProperties();
        props.setApiKey("test-secret-key");
        props.setModel("gemini-3.5-flash-lite");
        props.setBaseUrl("https://generativelanguage.googleapis.com");

        AtomicReference<String> capturedUrl = new AtomicReference<>();
        AtomicReference<String> capturedHeaderKey = new AtomicReference<>();

        ExchangeFunction exchange = req -> {
            capturedUrl.set(req.url().toString());
            capturedHeaderKey.set(req.headers().getFirst("x-goog-api-key"));
            String json = """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              { "text": "Nên ưu tiên nhập SKU ET-NT-01 trước." }
                            ]
                          }
                        }
                      ]
                    }
                    """;
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(json)
                    .build());
        };

        WebClient webClient = WebClient.builder().exchangeFunction(exchange).build();
        GeminiLlmClient client = new GeminiLlmClient(props, webClient);

        String reply = client.generateReply(
                "System grounding prompt",
                List.of(new ChatTurn("user", "Xin chào"), new ChatTurn("assistant", "Chào bạn")),
                "SKU nào cần nhập trước?"
        );

        assertEquals("Nên ưu tiên nhập SKU ET-NT-01 trước.", reply);
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
                capturedUrl.get());
        assertEquals("test-secret-key", capturedHeaderKey.get());
        assertFalse(capturedUrl.get().contains("test-secret-key"));
    }

    @Test
    void maps429ToRateLimitedBusinessException() {
        GeminiProperties props = new GeminiProperties();
        props.setApiKey("test-secret-key");

        ExchangeFunction exchange = req -> Mono.just(ClientResponse.create(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body("{\"error\":{\"code\":429,\"message\":\"Quota exceeded\"}}")
                .build());

        WebClient webClient = WebClient.builder().exchangeFunction(exchange).build();
        GeminiLlmClient client = new GeminiLlmClient(props, webClient);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> client.generateReply("sys", List.of(), "Phân tích tồn kho"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getHttpStatus());
        assertEquals("AI_LLM_RATE_LIMITED", ex.getErrorCode());
    }
}
