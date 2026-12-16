package com.example.querylab.dto;

import java.time.Instant;

public record PaymentSummaryDto(
        Long paymentId,
        String referenceCode,
        Long amountCents,
        String currency,
        String status,
        String paymentMethod,
        Instant createdAt
) {
}
