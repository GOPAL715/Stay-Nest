-- liquibase formatted sql

-- ============================================================================
-- Phase 4 — Payment lifecycle hardening.
--
-- The payments/refunds tables were created in V008 and already work for the
-- happy path. This migration adds ONLY what reconciliation genuinely needs,
-- and does not redesign the existing model:
--
--   payments  + provider, paid_at, failed_at, refunded_at, failure_reason,
--              version (optimistic lock)
--            + partial UNIQUE indexes on the Razorpay identifiers
--   refunds   + refunded_at, failure_reason
--            + partial UNIQUE index on razorpay_refund_id
--   payment_provider_events (new) — webhook de-duplication ledger
--   payment_idempotency_keys (new) — durable Idempotency-Key ledger
--
-- Rationale for the unique indexes: two rows sharing a Razorpay order or
-- payment id would mean the same provider transaction was recorded twice,
-- which is precisely the duplicate-payment bug Phase 4 exists to prevent.
-- They are PARTIAL (WHERE ... IS NOT NULL) because the column is populated
-- only once Razorpay has issued the identifier.
--
-- No data is deleted or rewritten. The new columns are nullable or have
-- defaults, so existing rows remain valid.
-- ============================================================================


-- changeset staynest:V016-payment-audit-columns id:016-payment-audit-columns
ALTER TABLE payments
    ADD COLUMN IF NOT EXISTS provider       VARCHAR(50)  NOT NULL DEFAULT 'RAZORPAY',
    ADD COLUMN IF NOT EXISTS paid_at        TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS failed_at      TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS refunded_at    TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS failure_reason VARCHAR(500),
    ADD COLUMN IF NOT EXISTS version        BIGINT       NOT NULL DEFAULT 0;

ALTER TABLE refunds
    ADD COLUMN IF NOT EXISTS refunded_at    TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS failure_reason VARCHAR(500);


-- changeset staynest:V016-precheck-duplicate-razorpay-ids id:016-precheck-duplicate-razorpay-ids splitStatements:false
-- Fail LOUDLY rather than silently deleting data to satisfy a new constraint.
--
-- If this raises, the pre-existing data genuinely contains duplicate provider
-- identifiers. That is a business-data problem to reconcile with the operator
-- — quietly discarding a payment row here would destroy the evidence and
-- could silently cancel a real customer's booking.
--
-- splitStatements:false is REQUIRED: this is a single PL/pgSQL DO block whose
-- body contains semicolons, and Liquibase would otherwise split it mid-statement
-- and send a fragment to PostgreSQL.
DO $$
DECLARE
    dup_orders   BIGINT;
    dup_payments BIGINT;
    dup_refunds  BIGINT;
BEGIN
    SELECT COUNT(*) INTO dup_orders FROM (
        SELECT razorpay_order_id FROM payments
        WHERE razorpay_order_id IS NOT NULL
        GROUP BY razorpay_order_id HAVING COUNT(*) > 1) d;

    SELECT COUNT(*) INTO dup_payments FROM (
        SELECT razorpay_payment_id FROM payments
        WHERE razorpay_payment_id IS NOT NULL
        GROUP BY razorpay_payment_id HAVING COUNT(*) > 1) d;

    SELECT COUNT(*) INTO dup_refunds FROM (
        SELECT razorpay_refund_id FROM refunds
        WHERE razorpay_refund_id IS NOT NULL
        GROUP BY razorpay_refund_id HAVING COUNT(*) > 1) d;

    IF dup_orders > 0 OR dup_payments > 0 OR dup_refunds > 0 THEN
        RAISE EXCEPTION
            'Cannot add payment uniqueness constraints: duplicate Razorpay identifiers exist '
            '(order_id dupes=%, payment_id dupes=%, refund_id dupes=%). '
            'Reconcile these rows manually before migrating — no data has been changed.',
            dup_orders, dup_payments, dup_refunds;
    END IF;
END $$;


-- changeset staynest:V016-unique-razorpay-identifiers id:016-unique-razorpay-identifiers
-- Partial unique indexes: NULLs are excluded so pre-Razorpay rows that have
-- no provider id can coexist.
CREATE UNIQUE INDEX IF NOT EXISTS uq_payments_razorpay_order_id
    ON payments (razorpay_order_id) WHERE razorpay_order_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_payments_razorpay_payment_id
    ON payments (razorpay_payment_id) WHERE razorpay_payment_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_refunds_razorpay_refund_id
    ON refunds (razorpay_refund_id) WHERE razorpay_refund_id IS NOT NULL;

-- Hot lookups for reconciliation.
CREATE INDEX IF NOT EXISTS idx_payments_status       ON payments (status);
CREATE INDEX IF NOT EXISTS idx_payments_booking_paid ON payments (booking_id, status);

-- changeset staynest:V016-payment-provider-events id:016-payment-provider-events
-- De-duplication ledger for provider callbacks (Razorpay webhooks).
--
-- Razorpay retries a delivery when it does not receive a 2xx, and it does not
-- guarantee a top-level event id in every payload. The dedup key is therefore:
--   * the provider-supplied event id when the payload carries one, else
--   * SHA-256 of the RAW request body, which Razorpay re-sends byte-for-byte.
-- Both are stable across retries, so a repeat delivery collides on the unique
-- constraint and is skipped instead of applied twice.
--
-- Only a SHA-256 digest is stored. The raw payload is NOT persisted: it can
-- contain customer identifiers and instrument details that have no business
-- living in the database, and the digest is sufficient for de-duplication.
CREATE TABLE payment_provider_events (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    provider      VARCHAR(50)  NOT NULL,
    event_id      VARCHAR(128) NOT NULL,
    event_type    VARCHAR(100),
    status        VARCHAR(30)  NOT NULL DEFAULT 'RECEIVED',
    payload_hash  VARCHAR(64),
    error_message VARCHAR(500),
    received_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    processed_at  TIMESTAMPTZ,
    -- created_by / updated_by come from the shared BaseEntity auditing
    -- superclass, so every entity in this schema carries them.
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by    VARCHAR(255),
    updated_by    VARCHAR(255),
    CONSTRAINT uq_payment_provider_events UNIQUE (provider, event_id)
);

CREATE INDEX idx_payment_provider_events_received ON payment_provider_events (received_at);


-- changeset staynest:V016-payment-idempotency-keys id:016-payment-idempotency-keys
-- Durable Idempotency-Key ledger.
--
-- Scoped to (user, operation, key) so two different users — or two different
-- operations — can never collide on the same key. The unique constraint IS the
-- concurrency guarantee: two simultaneous requests with the same key race to
-- INSERT, exactly one wins, and the loser reads the winner's stored response.
-- This deliberately replaces any in-process map, which would not survive a
-- restart and would not work across multiple instances.
--
-- request_hash detects a materially different request reusing an existing key,
-- which must be rejected rather than silently returning the old result.
CREATE TABLE payment_idempotency_keys (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    operation       VARCHAR(50)  NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    status          VARCHAR(30)  NOT NULL DEFAULT 'IN_PROGRESS',
    response_body   TEXT,
    -- created_at / updated_at are supplied by the shared BaseEntity auditing
    -- superclass rather than being maintained by hand.
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by      VARCHAR(255),
    updated_by      VARCHAR(255),
    CONSTRAINT uq_payment_idempotency UNIQUE (user_id, operation, idempotency_key)
);

CREATE INDEX idx_payment_idempotency_created ON payment_idempotency_keys (created_at);

-- rollback
-- DROP INDEX IF EXISTS idx_payment_idempotency_created;
-- DROP TABLE IF EXISTS payment_idempotency_keys;
-- DROP INDEX IF EXISTS idx_payment_provider_events_received;
-- DROP TABLE IF EXISTS payment_provider_events;
-- DROP INDEX IF EXISTS idx_payments_booking_paid;
-- DROP INDEX IF EXISTS idx_payments_status;
-- DROP INDEX IF EXISTS uq_refunds_razorpay_refund_id;
-- DROP INDEX IF EXISTS uq_payments_razorpay_payment_id;
-- DROP INDEX IF EXISTS uq_payments_razorpay_order_id;
-- ALTER TABLE refunds DROP COLUMN IF EXISTS failure_reason, DROP COLUMN IF EXISTS refunded_at;
-- ALTER TABLE payments DROP COLUMN IF EXISTS version,
--     DROP COLUMN IF EXISTS failure_reason,
--     DROP COLUMN IF EXISTS refunded_at,
--     DROP COLUMN IF EXISTS failed_at,
--     DROP COLUMN IF EXISTS paid_at,
--     DROP COLUMN IF EXISTS provider;
