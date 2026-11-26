-- Order & Checkout slice schema.
-- Portable across PostgreSQL 15+ and H2 2.x (PostgreSQL compatibility mode).
-- Cross-database choices are deliberate: VARCHAR(36) for UUIDs (both accept the
-- canonical string), BIGINT/INTEGER for minor units, TIMESTAMP WITH TIME ZONE,
-- and CHECK constraints as the last line of defence.

CREATE TABLE category (
    id   VARCHAR(64) PRIMARY KEY,
    name VARCHAR(120) NOT NULL
);

CREATE TABLE menu_item (
    id             VARCHAR(64) PRIMARY KEY,
    category_id    VARCHAR(64) NOT NULL,
    name           VARCHAR(120) NOT NULL,
    price_minor    BIGINT  NOT NULL CHECK (price_minor >= 0),
    currency       VARCHAR(3) NOT NULL,
    available_stock INTEGER NOT NULL CHECK (available_stock >= 0),
    available      BOOLEAN NOT NULL,
    version        INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT fk_menu_item_category FOREIGN KEY (category_id) REFERENCES category (id)
);

CREATE TABLE combo_offer (
    id                 VARCHAR(64) PRIMARY KEY,
    name               VARCHAR(120) NOT NULL,
    first_item_id      VARCHAR(64) NOT NULL,
    second_item_id     VARCHAR(64) NOT NULL,
    bundle_price_minor BIGINT NOT NULL CHECK (bundle_price_minor >= 0),
    active             BOOLEAN NOT NULL,
    CONSTRAINT fk_offer_first  FOREIGN KEY (first_item_id)  REFERENCES menu_item (id),
    CONSTRAINT fk_offer_second FOREIGN KEY (second_item_id) REFERENCES menu_item (id),
    CONSTRAINT ck_distinct_items CHECK (first_item_id <> second_item_id)
);

CREATE TABLE orders (
    id             VARCHAR(36) PRIMARY KEY,
    order_number   VARCHAR(32) NOT NULL UNIQUE,
    customer_name  VARCHAR(80) NOT NULL,
    status         VARCHAR(20) NOT NULL CHECK (status IN ('PENDING_PAYMENT', 'PAID')),
    currency       VARCHAR(3) NOT NULL,
    subtotal_minor BIGINT NOT NULL CHECK (subtotal_minor >= 0),
    discount_minor BIGINT NOT NULL CHECK (discount_minor >= 0),
    total_minor    BIGINT NOT NULL CHECK (total_minor >= 0),
    version        INTEGER NOT NULL DEFAULT 0,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    paid_at        TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_paid_at CHECK (
        (status = 'PAID' AND paid_at IS NOT NULL) OR
        (status = 'PENDING_PAYMENT' AND paid_at IS NULL)
    ),
    CONSTRAINT ck_total CHECK (total_minor = subtotal_minor - discount_minor)
);

CREATE TABLE order_line (
    id               VARCHAR(36) PRIMARY KEY,
    order_id         VARCHAR(36) NOT NULL,
    item_id          VARCHAR(64) NOT NULL,
    name_snapshot    VARCHAR(120) NOT NULL,
    unit_price_minor BIGINT  NOT NULL CHECK (unit_price_minor >= 0),
    quantity         INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 20),
    line_total_minor BIGINT  NOT NULL CHECK (line_total_minor >= 0),
    CONSTRAINT fk_order_line_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT uq_order_line_item UNIQUE (order_id, item_id)
);

CREATE TABLE idempotency_record (
    scope             VARCHAR(16)  NOT NULL CHECK (scope IN ('CREATE', 'PAY')),
    idem_key          VARCHAR(128) NOT NULL,
    payload_hash      VARCHAR(64)  NOT NULL,
    resource_id       VARCHAR(36),
    response_status   INTEGER      NOT NULL,
    response_snapshot TEXT         NOT NULL,
    request_id        VARCHAR(64)  NOT NULL,
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_idempotency PRIMARY KEY (scope, idem_key)
);

CREATE TABLE owner_account (
    id            VARCHAR(36) PRIMARY KEY,
    username      VARCHAR(80) NOT NULL UNIQUE,
    password_hash VARCHAR(256) NOT NULL,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Deterministic order numbers: C-1001, C-1002, ...
-- A sequence avoids the MAX+1 race explicitly forbidden in ADR-007.
CREATE SEQUENCE order_number_seq START WITH 1001 INCREMENT BY 1;

CREATE INDEX idx_orders_paid_queue ON orders (status, paid_at, order_number);
CREATE INDEX idx_order_line_order ON order_line (order_id);
