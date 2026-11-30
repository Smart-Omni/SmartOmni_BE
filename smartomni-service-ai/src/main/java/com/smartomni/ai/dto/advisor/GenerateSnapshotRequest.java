package com.smartomni.ai.dto.advisor;

public record GenerateSnapshotRequest(
        Integer periodDays,
        Boolean includeCalendarUplift
) {}
