CREATE TABLE customers (
    id          BIGSERIAL PRIMARY KEY,
    full_name   VARCHAR(120) NOT NULL,
    email       VARCHAR(160) NOT NULL UNIQUE,
    country     VARCHAR(2)   NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL
);

CREATE TABLE payments (
    id              BIGSERIAL PRIMARY KEY,
    customer_id     BIGINT       NOT NULL REFERENCES customers (id),
    reference_code  VARCHAR(40)  NOT NULL UNIQUE,
    amount_cents    BIGINT       NOT NULL,
    currency        VARCHAR(3)   NOT NULL,
    status          VARCHAR(24)  NOT NULL,
    payment_method  VARCHAR(24)  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL
);

CREATE TABLE payment_events (
    id          BIGSERIAL PRIMARY KEY,
    payment_id  BIGINT       NOT NULL REFERENCES payments (id),
    event_type  VARCHAR(32)  NOT NULL,
    details     VARCHAR(200) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL
);
