package com.example.querylab.dto;

import java.time.Instant;

public record CustomerPaymentDto(
        Long paymentId,
        String referenceCode,
        Long amountCents,
        String currency,
        String status,
        Instant createdAt,
        Long customerId,
        String customerName,
        String customerEmail,
        Long eventCount
) {
}
