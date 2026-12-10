package com.smartomni.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record ConfirmEmailRequest(
        @NotBlank(message = "Mã xác minh không được để trống")
        @Pattern(regexp = "\\d{6}", message = "Mã xác minh gồm 6 chữ số")
        String code) {
}
