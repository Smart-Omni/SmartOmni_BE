package com.smartomni.ai.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for Google Gemini REST API integration.
 * Annotated with {@link Component} because {@code AiServiceApplication} does not declare {@code @ConfigurationPropertiesScan}.
 */
@Component
@ConfigurationProperties(prefix = "smartomni.gemini")
@Getter
@Setter
public class GeminiProperties {

    private String apiKey = "";
    private String model = "gemini-3.5-flash-lite";
    private String baseUrl = "https://generativelanguage.googleapis.com";
    private int timeoutSeconds = 30;
    private double temperature = 0.25;
    private int maxOutputTokens = 1200;
}
