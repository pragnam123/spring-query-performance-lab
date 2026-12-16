package com.example.querylab.dto;

import java.time.Instant;

public record PaymentEventDto(
        Long eventId,
        Long paymentId,
        String eventType,
        String details,
        Instant createdAt
) {
}
