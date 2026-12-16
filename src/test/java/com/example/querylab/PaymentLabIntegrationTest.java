package com.example.querylab;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.querylab.config.QueryCountFilter;
import com.example.querylab.dto.CustomerPaymentDto;
import com.example.querylab.dto.LabStatsDto;
import com.example.querylab.dto.PageResponse;
import com.example.querylab.dto.PaymentEventDto;
import com.example.querylab.dto.PaymentSummaryDto;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "lab.seed.customers=50",
                "lab.seed.payments=500",
                "lab.seed.events=2500"
        }
)
class PaymentLabIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void databaseIsSeededWithExpectedCountsAndIndexes() {
        Long customers = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM customers", Long.class);
        Long payments = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payments", Long.class);
        Long events = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_events", Long.class);

        assertThat(customers).isEqualTo(50L);
        assertThat(payments).isEqualTo(500L);
        assertThat(events).isEqualTo(2500L);

        Integer indexCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM pg_indexes
                WHERE tablename IN ('payments', 'payment_events')
                  AND indexname IN ('idx_payments_created_id', 'idx_payment_events_type_created')
                """,
                Integer.class);
        assertThat(indexCount).isEqualTo(2);
    }

    @Test
    void nPlusOneSlowAndFixedReturnIdenticalDataAndPreventRegression() {
        ResponseEntity<List<CustomerPaymentDto>> slowResponse = restTemplate.exchange(
                "/api/payments/n-plus-one/slow?limit=25",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });

        ResponseEntity<List<CustomerPaymentDto>> fixedResponse = restTemplate.exchange(
                "/api/payments/n-plus-one/fixed?limit=25",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });

        assertThat(slowResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fixedResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(slowResponse.getBody()).hasSize(25);
        assertThat(fixedResponse.getBody()).isEqualTo(slowResponse.getBody());

        int slowQueries = readQueryCount(slowResponse);
        int fixedQueries = readQueryCount(fixedResponse);

        // N+1 must execute at least 1 + N queries; fixed DTO projection must execute exactly 1 query.
        assertThat(slowQueries).isGreaterThan(25);
        assertThat(fixedQueries).isEqualTo(1);
    }

    @Test
    void missingIndexSlowAndFixedReturnIdenticalData() {
        ResponseEntity<List<PaymentEventDto>> slowResponse = restTemplate.exchange(
                "/api/payments/index/slow?eventType=DISPUTE_OPENED&limit=20",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });

        ResponseEntity<List<PaymentEventDto>> fixedResponse = restTemplate.exchange(
                "/api/payments/index/fixed?eventType=DISPUTE_OPENED&limit=20",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });

        assertThat(slowResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fixedResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(slowResponse.getBody()).isNotEmpty();
        assertThat(fixedResponse.getBody()).isEqualTo(slowResponse.getBody());

        assertThat(readQueryCount(slowResponse)).isEqualTo(1);
        assertThat(readQueryCount(fixedResponse)).isEqualTo(1);
    }

    @Test
    void offsetAndKeysetPaginationReturnIdenticalDataForFirstAndDeepPages() {
        ResponseEntity<PageResponse<PaymentSummaryDto>> firstSlow = restTemplate.exchange(
                "/api/payments/pagination/slow?page=0&size=20",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });
        ResponseEntity<PageResponse<PaymentSummaryDto>> firstFixed = restTemplate.exchange(
                "/api/payments/pagination/fixed?size=20",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });

        assertThat(firstSlow.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(firstFixed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(firstFixed.getBody()).isEqualTo(firstSlow.getBody());

        // Fetch page 8 to obtain the cursor that starts page 9 (offset 180)
        ResponseEntity<PageResponse<PaymentSummaryDto>> page8 = restTemplate.exchange(
                "/api/payments/pagination/slow?page=8&size=20",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });
        PageResponse<PaymentSummaryDto> page8Body = page8.getBody();
        assertThat(page8Body).isNotNull();
        assertThat(page8Body.hasNext()).isTrue();

        ResponseEntity<PageResponse<PaymentSummaryDto>> page9Slow = restTemplate.exchange(
                "/api/payments/pagination/slow?page=9&size=20",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });
        String keysetUrl = String.format(
                "/api/payments/pagination/fixed?cursorCreatedAt=%s&cursorId=%d&size=20",
                page8Body.nextCursorCreatedAt(),
                page8Body.nextCursorId());
        ResponseEntity<PageResponse<PaymentSummaryDto>> page9Fixed = restTemplate.exchange(
                keysetUrl,
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {
                });

        assertThat(page9Slow.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page9Fixed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page9Fixed.getBody()).isEqualTo(page9Slow.getBody());

        // Offset pagination runs data + COUNT(*) = 2 queries; keyset runs 1 query.
        assertThat(readQueryCount(page9Slow)).isEqualTo(2);
        assertThat(readQueryCount(page9Fixed)).isEqualTo(1);
    }

    @Test
    void liveLabUiAndStatsEndpointAreAvailable() {
        ResponseEntity<String> uiResponse = restTemplate.getForEntity("/", String.class);
        assertThat(uiResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(uiResponse.getBody()).contains("spring-query-performance-lab");

        ResponseEntity<LabStatsDto> statsResponse = restTemplate.getForEntity("/api/payments/stats", LabStatsDto.class);
        assertThat(statsResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(statsResponse.getBody()).isEqualTo(new LabStatsDto(50L, 500L, 2500L));
    }

    private int readQueryCount(ResponseEntity<?> response) {
        String header = response.getHeaders().getFirst(QueryCountFilter.HEADER_NAME);
        assertThat(header)
                .as("Response must contain %s header", QueryCountFilter.HEADER_NAME)
                .isNotNull();
        return Integer.parseInt(header);
    }
}
