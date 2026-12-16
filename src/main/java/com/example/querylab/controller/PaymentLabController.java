package com.example.querylab.controller;

import com.example.querylab.dto.CustomerPaymentDto;
import com.example.querylab.dto.LabStatsDto;
import com.example.querylab.dto.PageResponse;
import com.example.querylab.dto.PaymentEventDto;
import com.example.querylab.dto.PaymentSummaryDto;
import com.example.querylab.service.PaymentLabService;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class PaymentLabController {

    private final PaymentLabService paymentLabService;

    public PaymentLabController(PaymentLabService paymentLabService) {
        this.paymentLabService = paymentLabService;
    }

    @GetMapping("/stats")
    public LabStatsDto stats() {
        return paymentLabService.getLabStats();
    }

    @GetMapping("/n-plus-one/slow")
    public List<CustomerPaymentDto> nPlusOneSlow(@RequestParam(defaultValue = "50") int limit) {
        return paymentLabService.getCustomerPaymentsSlow(limit);
    }

    @GetMapping("/n-plus-one/fixed")
    public List<CustomerPaymentDto> nPlusOneFixed(@RequestParam(defaultValue = "50") int limit) {
        return paymentLabService.getCustomerPaymentsFixed(limit);
    }

    @GetMapping("/index/slow")
    public List<PaymentEventDto> missingIndexSlow(
            @RequestParam(defaultValue = "DISPUTE_OPENED") String eventType,
            @RequestParam(defaultValue = "50") int limit) {
        return paymentLabService.getEventsByTypeSlow(eventType, limit);
    }

    @GetMapping("/index/fixed")
    public List<PaymentEventDto> missingIndexFixed(
            @RequestParam(defaultValue = "DISPUTE_OPENED") String eventType,
            @RequestParam(defaultValue = "50") int limit) {
        return paymentLabService.getEventsByTypeFixed(eventType, limit);
    }

    @GetMapping("/pagination/slow")
    public PageResponse<PaymentSummaryDto> paginationSlow(
            @RequestParam(defaultValue = "1800") int page,
            @RequestParam(defaultValue = "50") int size) {
        return paymentLabService.getPaymentsPageOffset(page, size);
    }

    @GetMapping("/pagination/fixed")
    public PageResponse<PaymentSummaryDto> paginationFixed(
            @RequestParam(required = false) Instant cursorCreatedAt,
            @RequestParam(required = false) Long cursorId,
            @RequestParam(defaultValue = "50") int size) {
        return paymentLabService.getPaymentsPageKeyset(cursorCreatedAt, cursorId, size);
    }
}
