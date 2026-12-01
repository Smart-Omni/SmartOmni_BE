package com.smartomni.ai.dto.advisor;

public record SendChatMessageResponse(
        ConversationSummaryDto conversation,
        ChatMessageDto userMessage,
        ChatMessageDto assistantMessage
) {}
