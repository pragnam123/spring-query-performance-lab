package com.example.querylab.dto;

public record LabStatsDto(
        long customersCount,
        long paymentsCount,
        long paymentEventsCount
) {
}
