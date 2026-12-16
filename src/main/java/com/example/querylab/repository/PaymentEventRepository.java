package com.example.querylab.repository;

import com.example.querylab.dto.PaymentEventDto;
import com.example.querylab.entity.PaymentEvent;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentEventRepository extends JpaRepository<PaymentEvent, Long> {

    @Query("""
            SELECT new com.example.querylab.dto.PaymentEventDto(
                e.id, e.payment.id, e.eventType, e.details, e.createdAt
            )
            FROM PaymentEvent e
            WHERE e.eventType = :eventType
            ORDER BY e.createdAt DESC, e.id DESC
            """)
    List<PaymentEventDto> findRecentByEventType(@Param("eventType") String eventType, Pageable pageable);
}
