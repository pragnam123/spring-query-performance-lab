package com.example.querylab.service;

import com.example.querylab.dto.CustomerPaymentDto;
import com.example.querylab.dto.LabStatsDto;
import com.example.querylab.dto.PageResponse;
import com.example.querylab.dto.PaymentEventDto;
import com.example.querylab.dto.PaymentSummaryDto;
import com.example.querylab.entity.Customer;
import com.example.querylab.entity.Payment;
import com.example.querylab.repository.CustomerRepository;
import com.example.querylab.repository.PaymentEventRepository;
import com.example.querylab.repository.PaymentRepository;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentLabService {

    private final CustomerRepository customerRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentEventRepository paymentEventRepository;
    private final EntityManager entityManager;

    public PaymentLabService(
            CustomerRepository customerRepository,
            PaymentRepository paymentRepository,
            PaymentEventRepository paymentEventRepository,
            EntityManager entityManager) {
        this.customerRepository = customerRepository;
        this.paymentRepository = paymentRepository;
        this.paymentEventRepository = paymentEventRepository;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true)
    public LabStatsDto getLabStats() {
        return new LabStatsDto(
                customerRepository.count(),
                paymentRepository.count(),
                paymentEventRepository.count());
    }

    /**
     * Case 1 (Slow): Fetches Payment entities and triggers lazy loading per row
     * for Customer and PaymentEvent collections (N+1 queries).
     */
    @Transactional(readOnly = true)
    public List<CustomerPaymentDto> getCustomerPaymentsSlow(int limit) {
        int safeLimit = clampLimit(limit);
        List<Payment> payments = paymentRepository.findLatestEntities(PageRequest.of(0, safeLimit));
        return payments.stream()
                .map(payment -> {
                    Customer customer = payment.getCustomer();
                    long eventCount = payment.getEvents().size();
                    return new CustomerPaymentDto(
                            payment.getId(),
                            payment.getReferenceCode(),
                            payment.getAmountCents(),
                            payment.getCurrency(),
                            payment.getStatus(),
                            payment.getCreatedAt(),
                            customer.getId(),
                            customer.getFullName(),
                            customer.getEmail(),
                            eventCount);
                })
                .toList();
    }

    /**
     * Case 1 (Fixed): Fetches the exact same data in one JPQL DTO projection query.
     */
    @Transactional(readOnly = true)
    public List<CustomerPaymentDto> getCustomerPaymentsFixed(int limit) {
        int safeLimit = clampLimit(limit);
        return paymentRepository.findLatestDtos(PageRequest.of(0, safeLimit));
    }

    /**
     * Case 2 (Slow): Disables index scans for this transaction only, forcing PostgreSQL
     * to run the Sequential Scan plan that occurs when the composite index is missing.
     */
    @Transactional(readOnly = true)
    public List<PaymentEventDto> getEventsByTypeSlow(String eventType, int limit) {
        int safeLimit = clampLimit(limit);
        entityManager.createNativeQuery("SET LOCAL enable_indexscan = off").executeUpdate();
        entityManager.createNativeQuery("SET LOCAL enable_bitmapscan = off").executeUpdate();
        entityManager.createNativeQuery("SET LOCAL enable_indexonlyscan = off").executeUpdate();
        return paymentEventRepository.findRecentByEventType(eventType, PageRequest.of(0, safeLimit));
    }

    /**
     * Case 2 (Fixed): Runs the exact same query using idx_payment_events_type_created.
     */
    @Transactional(readOnly = true)
    public List<PaymentEventDto> getEventsByTypeFixed(String eventType, int limit) {
        int safeLimit = clampLimit(limit);
        return paymentEventRepository.findRecentByEventType(eventType, PageRequest.of(0, safeLimit));
    }

    /**
     * Case 3 (Slow): Offset pagination scans and discards (page * size) rows plus runs COUNT(*).
     */
    @Transactional(readOnly = true)
    public PageResponse<PaymentSummaryDto> getPaymentsPageOffset(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = clampLimit(size);
        Page<PaymentSummaryDto> result = paymentRepository.findSummariesOffset(PageRequest.of(safePage, safeSize));
        List<PaymentSummaryDto> items = result.getContent();
        boolean hasNext = result.hasNext();
        return toPageResponse(items, safeSize, hasNext);
    }

    /**
     * Case 3 (Fixed): Keyset (seek) pagination jumps straight to the cursor via the index
     * and fetches (size + 1) rows to determine hasNext without running COUNT(*).
     */
    @Transactional(readOnly = true)
    public PageResponse<PaymentSummaryDto> getPaymentsPageKeyset(
            Instant cursorCreatedAt,
            Long cursorId,
            int size) {
        int safeSize = clampLimit(size);
        List<PaymentSummaryDto> fetched;
        if (cursorCreatedAt == null || cursorId == null) {
            fetched = paymentRepository.findFirstSummariesKeyset(PageRequest.of(0, safeSize + 1));
        } else {
            List<Object[]> rows = paymentRepository.findSummariesKeysetAfterRaw(
                    cursorCreatedAt, cursorId, safeSize + 1);
            fetched = rows.stream().map(this::mapRowToSummary).toList();
        }

        boolean hasNext = fetched.size() > safeSize;
        List<PaymentSummaryDto> items = hasNext ? fetched.subList(0, safeSize) : fetched;
        return toPageResponse(items, safeSize, hasNext);
    }

    private PaymentSummaryDto mapRowToSummary(Object[] row) {
        Instant createdAt = switch (row[6]) {
            case Instant inst -> inst;
            case Timestamp ts -> ts.toInstant();
            case java.time.OffsetDateTime odt -> odt.toInstant();
            default -> Instant.parse(row[6].toString());
        };
        return new PaymentSummaryDto(
                ((Number) row[0]).longValue(),
                (String) row[1],
                ((Number) row[2]).longValue(),
                (String) row[3],
                (String) row[4],
                (String) row[5],
                createdAt);
    }

    private PageResponse<PaymentSummaryDto> toPageResponse(
            List<PaymentSummaryDto> items,
            int size,
            boolean hasNext) {
        if (items.isEmpty() || !hasNext) {
            return new PageResponse<>(items, size, hasNext, null, null);
        }
        PaymentSummaryDto last = items.get(items.size() - 1);
        return new PageResponse<>(items, size, true, last.createdAt(), last.paymentId());
    }

    private int clampLimit(int limit) {
        return Math.max(1, Math.min(limit, 200));
    }
}
