package com.smartomni.ai.dto.advisor;

import java.time.Instant;

public record ConversationSummaryDto(
        Long id,
        String title,
        Long activeSnapshotId,
        int messageCount,
        Instant createdAt,
        Instant updatedAt
) {}
