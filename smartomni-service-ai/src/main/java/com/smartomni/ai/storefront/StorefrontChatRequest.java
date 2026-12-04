package com.smartomni.ai.storefront;

/**
 * A shopper's question. The client sends ids only: product facts are loaded server-side from the public catalog,
 * so a forged name, price or description can never reach the prompt. No chat history: each question stands alone.
 */
public record StorefrontChatRequest(String message, Long productId, Long variantId) {
}
