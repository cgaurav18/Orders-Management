-- =============================================================================
-- V1 – core schema for the multi-warehouse fulfillment platform
--
-- Conventions
--   * UUID primary keys: safe to generate in any API/worker instance, and not
--     guessable (prevents ID-enumeration attacks on /orders/{id}).
--   * Every business table carries organization_id  -> tenant isolation.
--   * Business rules that must NEVER be violated are enforced by the database
--     (CHECK / UNIQUE constraints), not only by Java code. Java can have bugs
--     and race conditions; constraints cannot be bypassed.
-- =============================================================================


-- -----------------------------------------------------------------------------
-- Tenancy
-- -----------------------------------------------------------------------------
CREATE TABLE organizations (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name                    VARCHAR(200) NOT NULL UNIQUE,
    -- configurable fulfillment rules (used by the allocation engine)
    allow_split_shipments   BOOLEAN      NOT NULL DEFAULT TRUE,
    max_split_warehouses    INT          NOT NULL DEFAULT 3 CHECK (max_split_warehouses >= 1),
    reservation_ttl_minutes INT          NOT NULL DEFAULT 30 CHECK (reservation_ttl_minutes > 0),
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);


-- -----------------------------------------------------------------------------
-- Warehouses
-- -----------------------------------------------------------------------------
CREATE TABLE warehouses (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id  UUID         NOT NULL REFERENCES organizations (id),
    code             VARCHAR(30)  NOT NULL,
    name             VARCHAR(200) NOT NULL,
    city             VARCHAR(100) NOT NULL,
    country          VARCHAR(2)   NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE'
                     CHECK (status IN ('ACTIVE', 'INACTIVE', 'MAINTENANCE')),
    -- lower number = preferred by the allocation engine
    priority         INT          NOT NULL DEFAULT 100,
    -- region codes this warehouse can deliver to, e.g. {MH,GJ,KA}
    delivery_regions TEXT[]       NOT NULL DEFAULT '{}',
    version          BIGINT       NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (organization_id, code)
);
CREATE INDEX idx_warehouses_org ON warehouses (organization_id);


-- -----------------------------------------------------------------------------
-- Identity: human users (JWT) and machine clients (API key)
-- -----------------------------------------------------------------------------
CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID         REFERENCES organizations (id),
    email           VARCHAR(255) NOT NULL UNIQUE,
    password_hash   VARCHAR(100) NOT NULL,           -- BCrypt
    role            VARCHAR(30)  NOT NULL
                    CHECK (role IN ('SUPER_ADMIN', 'ORG_ADMIN', 'WAREHOUSE_MANAGER')),
    -- a warehouse manager is scoped to exactly one warehouse
    warehouse_id    UUID         REFERENCES warehouses (id),
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- only the platform super admin lives outside an organization
    CONSTRAINT chk_user_org CHECK ((role = 'SUPER_ADMIN') = (organization_id IS NULL)),
    CONSTRAINT chk_user_wh  CHECK ((role = 'WAREHOUSE_MANAGER') = (warehouse_id IS NOT NULL))
);

-- Sales channels (web store, marketplace, POS ...) authenticate with an API key.
-- We store only a SHA-256 hash of the key: a DB leak does not leak usable keys.
CREATE TABLE api_clients (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID         NOT NULL REFERENCES organizations (id),
    name            VARCHAR(200) NOT NULL,
    channel         VARCHAR(50)  NOT NULL,
    key_prefix      VARCHAR(16)  NOT NULL,           -- first chars, for display only
    key_hash        VARCHAR(64)  NOT NULL UNIQUE,    -- sha256 hex
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);


-- -----------------------------------------------------------------------------
-- Catalogue & inventory
-- -----------------------------------------------------------------------------
-- One row = one sellable SKU (we do not model variants separately).
CREATE TABLE products (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID          NOT NULL REFERENCES organizations (id),
    sku             VARCHAR(64)   NOT NULL,
    name            VARCHAR(200)  NOT NULL,
    unit_price      NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0),
    active          BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    UNIQUE (organization_id, sku)
);

-- Stock of one product in one warehouse (independent per warehouse).
--   available = free to sell
--   reserved  = held for orders that are not shipped yet
--   on hand   = available + reserved
-- The CHECKs make negative stock physically impossible, even under races.
CREATE TABLE inventory (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID        NOT NULL REFERENCES organizations (id),
    warehouse_id    UUID        NOT NULL REFERENCES warehouses (id),
    product_id      UUID        NOT NULL REFERENCES products (id),
    available       INT         NOT NULL DEFAULT 0 CHECK (available >= 0),
    reserved        INT         NOT NULL DEFAULT 0 CHECK (reserved >= 0),
    version         BIGINT      NOT NULL DEFAULT 0,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (warehouse_id, product_id)
);
CREATE INDEX idx_inventory_product ON inventory (product_id);

-- Append-only ledger: every change of available/reserved is recorded here.
CREATE TABLE inventory_movements (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID        NOT NULL REFERENCES organizations (id),
    inventory_id    UUID        NOT NULL REFERENCES inventory (id),
    type            VARCHAR(20) NOT NULL
                    CHECK (type IN ('ADJUSTMENT', 'RESERVE', 'RELEASE', 'SHIP')),
    available_delta INT         NOT NULL,
    reserved_delta  INT         NOT NULL,
    order_id        UUID,
    reason          VARCHAR(500),
    actor           VARCHAR(255),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_movements_inventory ON inventory_movements (inventory_id, created_at);


-- -----------------------------------------------------------------------------
-- Orders
-- -----------------------------------------------------------------------------
-- Lifecycle (we reserve stock BEFORE taking payment, so we never charge for
-- items we cannot ship; an unpaid reservation simply expires):
--   PENDING -> INVENTORY_RESERVED -> PAYMENT_CONFIRMED -> PROCESSING -> SHIPPED -> DELIVERED
--   any non-final state -> CANCELLED | FAILED
CREATE TABLE orders (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id    UUID           NOT NULL REFERENCES organizations (id),
    api_client_id      UUID           REFERENCES api_clients (id),
    channel            VARCHAR(50)    NOT NULL,
    external_order_ref VARCHAR(100)   NOT NULL,   -- order number in the sales channel
    idempotency_key    VARCHAR(100)   NOT NULL,
    request_hash       VARCHAR(64)    NOT NULL,   -- same key + different body => reject
    status             VARCHAR(30)    NOT NULL
                       CHECK (status IN ('PENDING', 'INVENTORY_RESERVED', 'PAYMENT_CONFIRMED',
                                         'PROCESSING', 'SHIPPED', 'DELIVERED',
                                         'CANCELLED', 'FAILED')),
    customer_name      VARCHAR(200)   NOT NULL,
    customer_email     VARCHAR(255)   NOT NULL,
    shipping_address   VARCHAR(500)   NOT NULL,
    shipping_region    VARCHAR(20)    NOT NULL,
    total_amount       NUMERIC(12, 2) NOT NULL CHECK (total_amount >= 0),
    currency           VARCHAR(3)     NOT NULL DEFAULT 'INR',
    correlation_id     UUID           NOT NULL,   -- follows the order through logs & events
    failure_reason     VARCHAR(500),
    version            BIGINT         NOT NULL DEFAULT 0,   -- optimistic locking
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ    NOT NULL DEFAULT now(),
    -- the two duplicate guards: retried request, and same order sent twice
    UNIQUE (organization_id, idempotency_key),
    UNIQUE (organization_id, channel, external_order_ref)
);
CREATE INDEX idx_orders_org_status ON orders (organization_id, status, created_at);

CREATE TABLE order_items (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   UUID           NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    product_id UUID           NOT NULL REFERENCES products (id),
    sku        VARCHAR(64)    NOT NULL,
    quantity   INT            NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0)
);
CREATE INDEX idx_order_items_order ON order_items (order_id);

-- Audit trail of every state transition.
CREATE TABLE order_status_history (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id    UUID        NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    from_status VARCHAR(30),
    to_status   VARCHAR(30) NOT NULL,
    reason      VARCHAR(500),
    actor       VARCHAR(255),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_status_history_order ON order_status_history (order_id, created_at);

-- Result of the allocation engine: which warehouse holds how much for the order.
-- An order split across 2 warehouses has rows for both.
-- UNIQUE(order, warehouse, product) is the last line of defence against
-- reserving the same stock twice when a job is redelivered.
CREATE TABLE reservations (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id     UUID        NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    warehouse_id UUID        NOT NULL REFERENCES warehouses (id),
    product_id   UUID        NOT NULL REFERENCES products (id),
    quantity     INT         NOT NULL CHECK (quantity > 0),
    status       VARCHAR(20) NOT NULL DEFAULT 'RESERVED'
                 CHECK (status IN ('RESERVED', 'RELEASED', 'SHIPPED')),
    expires_at   TIMESTAMPTZ NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (order_id, warehouse_id, product_id)
);
CREATE INDEX idx_reservations_expiry ON reservations (expires_at) WHERE status = 'RESERVED';


-- -----------------------------------------------------------------------------
-- Payments & shipments (simulated external providers)
-- -----------------------------------------------------------------------------
CREATE TABLE payments (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id            UUID           NOT NULL UNIQUE REFERENCES orders (id),
    provider            VARCHAR(50)    NOT NULL,
    provider_payment_id VARCHAR(100)   UNIQUE,
    status              VARCHAR(20)    NOT NULL
                        CHECK (status IN ('PENDING', 'CONFIRMED', 'FAILED', 'REFUNDED')),
    amount              NUMERIC(12, 2) NOT NULL,
    attempts            INT            NOT NULL DEFAULT 0,
    last_error          VARCHAR(500),
    -- timestamp of the newest webhook applied; older (out-of-order) events are ignored
    last_event_at       TIMESTAMPTZ,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- One shipment per (order, warehouse): a split order ships in several parcels.
CREATE TABLE shipments (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id             UUID         NOT NULL REFERENCES orders (id),
    warehouse_id         UUID         NOT NULL REFERENCES warehouses (id),
    provider             VARCHAR(50)  NOT NULL,
    provider_shipment_id VARCHAR(100) UNIQUE,
    tracking_number      VARCHAR(100),
    status               VARCHAR(20)  NOT NULL
                         CHECK (status IN ('PENDING', 'CREATED', 'IN_TRANSIT', 'DELIVERED', 'FAILED')),
    attempts             INT          NOT NULL DEFAULT 0,
    last_error           VARCHAR(500),
    last_event_at        TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (order_id, warehouse_id)
);
CREATE INDEX idx_shipments_status ON shipments (status, updated_at);


-- -----------------------------------------------------------------------------
-- Reliability infrastructure
-- -----------------------------------------------------------------------------
-- Transactional outbox: domain events are inserted in the SAME transaction as
-- the business change. A relay publishes them to RabbitMQ afterwards.
-- => an event is never lost and never published for a rolled-back change.
CREATE TABLE outbox_events (
    id               UUID PRIMARY KEY,            -- = message id seen by consumers
    organization_id  UUID,
    aggregate_type   VARCHAR(50)  NOT NULL,
    aggregate_id     UUID         NOT NULL,
    event_type       VARCHAR(100) NOT NULL,
    event_version    INT          NOT NULL,
    payload          JSONB        NOT NULL,
    correlation_id   UUID         NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at     TIMESTAMPTZ,
    publish_attempts INT          NOT NULL DEFAULT 0,
    last_error       VARCHAR(500)
);
CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

-- Idempotent consumers: a consumer records each message id it has handled,
-- in the same transaction as its side effects. A redelivered message whose
-- id is already here is acknowledged and skipped.
CREATE TABLE processed_messages (
    consumer     VARCHAR(100) NOT NULL,
    message_id   UUID         NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, message_id)
);

-- Incoming provider webhooks, de-duplicated by the provider's event id.
CREATE TABLE webhook_events (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider     VARCHAR(50)  NOT NULL,
    event_id     VARCHAR(100) NOT NULL,
    event_type   VARCHAR(100) NOT NULL,
    payload      JSONB        NOT NULL,
    received_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (provider, event_id)
);

-- Jobs that exhausted their retries (copied from the dead-letter queue) so an
-- admin can inspect and replay them through the API.
CREATE TABLE failed_jobs (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    queue        VARCHAR(100) NOT NULL,
    message_id   UUID,
    event_type   VARCHAR(100),
    organization_id UUID,
    payload      JSONB        NOT NULL,
    error        VARCHAR(2000),
    attempts     INT          NOT NULL DEFAULT 0,
    status       VARCHAR(20)  NOT NULL DEFAULT 'FAILED'
                 CHECK (status IN ('FAILED', 'REPLAYED', 'DISCARDED')),
    failed_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    replayed_at  TIMESTAMPTZ,
    replay_count INT          NOT NULL DEFAULT 0
);
CREATE INDEX idx_failed_jobs_status ON failed_jobs (status, failed_at);

-- ShedLock: makes sure each scheduled job runs on only ONE api instance at a time.
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);


-- -----------------------------------------------------------------------------
-- Least privilege: audit tables are append-only for the runtime user.
-- (Default privileges grant SELECT/INSERT/UPDATE/DELETE; we take two back.)
-- -----------------------------------------------------------------------------
REVOKE UPDATE, DELETE ON inventory_movements, order_status_history FROM ${appUser};
