package com.smartomni.ai.storefront;

/**
 * Chatbot answer. {@code inScope=false} means {@code reply} is the fixed refusal.
 * {@code productName} is set when the question was answered with a product's context.
 */
public record StorefrontChatResponse(String reply, boolean inScope, String productName) {
}
