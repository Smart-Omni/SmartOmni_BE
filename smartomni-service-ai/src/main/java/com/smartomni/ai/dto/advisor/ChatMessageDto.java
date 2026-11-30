package com.smartomni.ai.dto.advisor;

import java.time.Instant;
import java.util.Map;

public record ChatMessageDto(
        Long id,
        String role,
        String content,
        Map<String, Object> contextMeta,
        Instant createdAt
) {}
