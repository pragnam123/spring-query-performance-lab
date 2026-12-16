package com.example.querylab.repository;

import com.example.querylab.dto.CustomerPaymentDto;
import com.example.querylab.dto.PaymentSummaryDto;
import com.example.querylab.entity.Payment;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    @Query("""
            SELECT p
            FROM Payment p
            ORDER BY p.createdAt DESC, p.id DESC
            """)
    List<Payment> findLatestEntities(Pageable pageable);

    @Query("""
            SELECT new com.example.querylab.dto.CustomerPaymentDto(
                p.id, p.referenceCode, p.amountCents, p.currency, p.status, p.createdAt,
                c.id, c.fullName, c.email,
                (SELECT COUNT(e.id) FROM PaymentEvent e WHERE e.payment = p)
            )
            FROM Payment p
            JOIN p.customer c
            ORDER BY p.createdAt DESC, p.id DESC
            """)
    List<CustomerPaymentDto> findLatestDtos(Pageable pageable);

    @Query("""
            SELECT new com.example.querylab.dto.PaymentSummaryDto(
                p.id, p.referenceCode, p.amountCents, p.currency, p.status, p.paymentMethod, p.createdAt
            )
            FROM Payment p
            ORDER BY p.createdAt DESC, p.id DESC
            """)
    Page<PaymentSummaryDto> findSummariesOffset(Pageable pageable);

    @Query("""
            SELECT new com.example.querylab.dto.PaymentSummaryDto(
                p.id, p.referenceCode, p.amountCents, p.currency, p.status, p.paymentMethod, p.createdAt
            )
            FROM Payment p
            ORDER BY p.createdAt DESC, p.id DESC
            """)
    List<PaymentSummaryDto> findFirstSummariesKeyset(Pageable pageable);

    @Query(value = """
            SELECT p.id, p.reference_code, p.amount_cents, p.currency, p.status, p.payment_method, p.created_at
            FROM payments p
            WHERE (p.created_at, p.id) < (:cursorCreatedAt, :cursorId)
            ORDER BY p.created_at DESC, p.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> findSummariesKeysetAfterRaw(
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") Long cursorId,
            @Param("limit") int limit);
}
