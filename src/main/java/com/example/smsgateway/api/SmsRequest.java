package com.example.smsgateway.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SmsRequest(
        @NotBlank @Size(max = 64) String requestId,

        @NotBlank
        @Pattern(regexp = "^\\+?[1-9]\\d{6,14}$", message = "must be an international MSISDN (E.164)")
        String msisdn,

        @NotBlank @Size(max = 1600) String message,

        @NotBlank
        @Pattern(regexp = "^(?=.*[A-Za-z])[A-Za-z0-9 ._-]{1,11}$|^\\+?\\d{1,15}$",
                message = "must be up to 11 alphanumeric characters or up to 15 digits")
        String senderName) {
}
