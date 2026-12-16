CREATE INDEX idx_payments_customer_id
    ON payments (customer_id);

CREATE INDEX idx_payments_created_id
    ON payments (created_at DESC, id DESC);

CREATE INDEX idx_payment_events_payment_id
    ON payment_events (payment_id);

CREATE INDEX idx_payment_events_type_created
    ON payment_events (event_type, created_at DESC, id DESC);
