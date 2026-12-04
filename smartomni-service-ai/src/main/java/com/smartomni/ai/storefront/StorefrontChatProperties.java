package com.smartomni.ai.storefront;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Settings for the anonymous storefront chatbot ({@code smartomni.storefront-chat.*}).
 * Annotated with {@link Component} because the ai-service has no {@code @ConfigurationPropertiesScan}.
 */
@Component
@ConfigurationProperties(prefix = "smartomni.storefront-chat")
@Getter
@Setter
public class StorefrontChatProperties {

    /** Kill switch: when false the endpoint answers 404. */
    private boolean enabled = true;

    private int maxMessageLength = 1000;

    /** Requests one client IP may send per window. */
    private int ipLimit = 20;
    private int ipWindowMinutes = 10;

    /** Requests one shop may receive per window (caps Gemini cost even if IPs rotate). */
    private int shopLimit = 500;
    private int shopWindowMinutes = 60;

    /** Products listed in the prompt (newest first, max 50 = catalog page size cap). */
    private int maxProducts = 50;

    /** Cache lifetime of a shop's profile + product list. */
    private int cacheSeconds = 60;
    private int cacheMaxEntries = 200;

    private int maxDescriptionChars = 2000;

    private double temperature = 0.2;
    private int maxOutputTokens = 512;
}
