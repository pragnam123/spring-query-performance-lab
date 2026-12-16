package com.example.querylab.config;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Populates deterministic sample data (5,000 customers, 100,000 payments, 500,000 events)
 * when the database is empty. Uses a fixed random seed so every run produces identical rows.
 * Reports Health UP only after seeding and ANALYZE finish.
 */
@Component
@ConditionalOnProperty(name = "lab.seed.enabled", havingValue = "true", matchIfMissing = true)
public class DataSeeder implements ApplicationRunner, HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);
    private static final int BATCH_SIZE = 5_000;
    private static final Instant BASE_TIME = Instant.parse("2026-01-01T00:00:00Z");

    private static final String[] COUNTRIES = {"US", "GB", "DE", "IN", "CA", "SG", "AU", "FR"};
    private static final String[] CURRENCIES = {"USD", "EUR", "GBP", "INR"};
    private static final String[] STATUSES = {"SUCCEEDED", "SUCCEEDED", "SUCCEEDED", "PENDING", "FAILED", "REFUNDED"};
    private static final String[] METHODS = {"CARD", "BANK_TRANSFER", "UPI", "WALLET"};

    private final JdbcTemplate jdbcTemplate;
    private final long randomSeed;
    private final int customersCount;
    private final int paymentsCount;
    private final int eventsCount;
    private volatile boolean ready = false;

    public DataSeeder(
            JdbcTemplate jdbcTemplate,
            @Value("${lab.seed.random-seed:42}") long randomSeed,
            @Value("${lab.seed.customers:5000}") int customersCount,
            @Value("${lab.seed.payments:100000}") int paymentsCount,
            @Value("${lab.seed.events:500000}") int eventsCount) {
        this.jdbcTemplate = jdbcTemplate;
        this.randomSeed = randomSeed;
        this.customersCount = customersCount;
        this.paymentsCount = paymentsCount;
        this.eventsCount = eventsCount;
    }

    @Override
    public Health health() {
        return ready
                ? Health.up().withDetail("seeded", true).build()
                : Health.outOfService().withDetail("seeding", "in_progress").build();
    }

    @Override
    public void run(ApplicationArguments args) {
        Long existingPayments = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payments", Long.class);
        if (existingPayments != null && existingPayments > 0) {
            log.info("Database already seeded ({} payments found), skipping seed.", existingPayments);
            ready = true;
            return;
        }

        long startMs = System.currentTimeMillis();
        Random random = new Random(randomSeed);

        log.info("Seeding {} customers, {} payments, {} payment events (seed={})...",
                customersCount, paymentsCount, eventsCount, randomSeed);

        seedCustomers(random);
        seedPayments(random);
        seedPaymentEvents(random);
        resetSequences();
        analyzeTables();

        ready = true;
        long elapsedMs = System.currentTimeMillis() - startMs;
        log.info("Database seeding completed in {} ms.", elapsedMs);
    }

    private void seedCustomers(Random random) {
        String sql = "INSERT INTO customers (id, full_name, email, country, created_at) VALUES (?, ?, ?, ?, ?)";
        List<Object[]> batch = new ArrayList<>(BATCH_SIZE);

        for (int i = 1; i <= customersCount; i++) {
            String name = "Customer " + i;
            String email = "customer." + i + "@example.com";
            String country = COUNTRIES[random.nextInt(COUNTRIES.length)];
            Timestamp createdAt = Timestamp.from(BASE_TIME.plusSeconds(random.nextInt(365 * 24 * 3600)));
            batch.add(new Object[]{(long) i, name, email, country, createdAt});

            if (batch.size() == BATCH_SIZE || i == customersCount) {
                jdbcTemplate.batchUpdate(sql, batch);
                batch.clear();
            }
        }
    }

    private void seedPayments(Random random) {
        String sql = """
                INSERT INTO payments
                    (id, customer_id, reference_code, amount_cents, currency, status, payment_method, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        List<Object[]> batch = new ArrayList<>(BATCH_SIZE);

        for (int i = 1; i <= paymentsCount; i++) {
            long customerId = 1L + random.nextInt(customersCount);
            String referenceCode = String.format("PAY-%06d", i);
            long amountCents = 100L + random.nextInt(250_000);
            String currency = CURRENCIES[random.nextInt(CURRENCIES.length)];
            String status = STATUSES[random.nextInt(STATUSES.length)];
            String method = METHODS[random.nextInt(METHODS.length)];
            long offsetSeconds = random.nextInt(365 * 24 * 3600);
            Timestamp createdAt = Timestamp.from(BASE_TIME.plusSeconds(offsetSeconds));

            batch.add(new Object[]{
                    (long) i, customerId, referenceCode, amountCents, currency, status, method, createdAt
            });

            if (batch.size() == BATCH_SIZE || i == paymentsCount) {
                jdbcTemplate.batchUpdate(sql, batch);
                batch.clear();
            }
        }
    }

    private void seedPaymentEvents(Random random) {
        String sql = "INSERT INTO payment_events (id, payment_id, event_type, details, created_at) VALUES (?, ?, ?, ?, ?)";
        List<Object[]> batch = new ArrayList<>(BATCH_SIZE);

        for (int i = 1; i <= eventsCount; i++) {
            long paymentId = 1L + random.nextInt(paymentsCount);
            String eventType = pickEventType(random.nextInt(100));
            String details = "Event " + eventType + " processed for payment " + paymentId;
            long offsetSeconds = random.nextInt(365 * 24 * 3600);
            Timestamp createdAt = Timestamp.from(BASE_TIME.plusSeconds(offsetSeconds));

            batch.add(new Object[]{(long) i, paymentId, eventType, details, createdAt});

            if (batch.size() == BATCH_SIZE || i == eventsCount) {
                jdbcTemplate.batchUpdate(sql, batch);
                batch.clear();
            }
        }
    }

    private String pickEventType(int roll) {
        if (roll < 35) {
            return "CREATED";
        }
        if (roll < 65) {
            return "AUTHORIZED";
        }
        if (roll < 90) {
            return "CAPTURED";
        }
        if (roll < 98) {
            return "SETTLED";
        }
        return "DISPUTE_OPENED";
    }

    private void resetSequences() {
        jdbcTemplate.execute("SELECT setval(pg_get_serial_sequence('customers', 'id'), COALESCE(MAX(id), 1)) FROM customers");
        jdbcTemplate.execute("SELECT setval(pg_get_serial_sequence('payments', 'id'), COALESCE(MAX(id), 1)) FROM payments");
        jdbcTemplate.execute("SELECT setval(pg_get_serial_sequence('payment_events', 'id'), COALESCE(MAX(id), 1)) FROM payment_events");
    }

    private void analyzeTables() {
        jdbcTemplate.execute("ANALYZE customers");
        jdbcTemplate.execute("ANALYZE payments");
        jdbcTemplate.execute("ANALYZE payment_events");
    }
}
