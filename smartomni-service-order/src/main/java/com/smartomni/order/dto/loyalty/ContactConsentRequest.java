package com.smartomni.order.dto.loyalty;

import jakarta.validation.constraints.NotNull;

public record ContactConsentRequest(@NotNull(message = "granted is required") Boolean granted) {
}
