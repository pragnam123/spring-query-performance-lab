package com.example.querylab.dto;

import java.time.Instant;
import java.util.List;

public record PageResponse<T>(
        List<T> items,
        int size,
        boolean hasNext,
        Instant nextCursorCreatedAt,
        Long nextCursorId
) {
}
