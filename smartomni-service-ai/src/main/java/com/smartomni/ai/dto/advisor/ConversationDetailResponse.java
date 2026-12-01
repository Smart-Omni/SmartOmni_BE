package com.smartomni.ai.dto.advisor;

import java.time.Instant;
import java.util.List;

public record ConversationDetailResponse(
        Long id,
        String title,
        Long activeSnapshotId,
        Instant createdAt,
        Instant updatedAt,
        List<ChatMessageDto> messages
) {}
