-- Initial schema: the original schema.sql, unchanged, so a database created
-- by the old spring.sql.init setup can be baselined at this version.

-- =============================================
-- ACCOUNTS TABLE
-- Thin projection. NOT the source of truth.
-- The real balance lives in the event stream.
-- =============================================
CREATE TABLE IF NOT EXISTS accounts (
                                        account_id         UUID         PRIMARY KEY,
                                        owner_name         VARCHAR(255) NOT NULL,
    account_type       VARCHAR(50)  NOT NULL CONSTRAINT chk_account_type
    CHECK (account_type IN ('CHECKING', 'SAVINGS')),
    currency           VARCHAR(3)   NOT NULL DEFAULT 'USD',
    overdraft_enabled  BOOLEAN      NOT NULL DEFAULT FALSE,
    current_version    BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
    );

-- =============================================
-- EVENT STORE (THE SOURCE OF TRUTH)
-- This table is append-only. Never UPDATE or DELETE.
-- Every event is an immutable fact.
-- =============================================
CREATE TABLE IF NOT EXISTS account_events (
                                              event_id            BIGSERIAL    PRIMARY KEY,
                                              account_id          UUID         NOT NULL REFERENCES accounts(account_id),
    event_type          VARCHAR(50)  NOT NULL,
    transaction_id      UUID         NOT NULL,
    amount              NUMERIC(19,4) NOT NULL,
    entry_type          VARCHAR(10)  NOT NULL CONSTRAINT chk_entry_type
    CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    balance_after       NUMERIC(19,4) NOT NULL,
    event_data          JSONB        NOT NULL DEFAULT '{}',
    idempotency_key     VARCHAR(255) NOT NULL,
    sequence_number     BIGINT       NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT uq_account_sequence UNIQUE (account_id, sequence_number),
    CONSTRAINT uq_idempotency    UNIQUE (idempotency_key)
    );

-- =============================================
-- SNAPSHOTS (Performance optimization)
-- Stores periodic balance checkpoints
-- so we don't replay all events every time.
-- =============================================
CREATE TABLE IF NOT EXISTS account_snapshots (
                                                 snapshot_id     BIGSERIAL   PRIMARY KEY,
                                                 account_id      UUID        NOT NULL REFERENCES accounts(account_id),
    balance         NUMERIC(19,4) NOT NULL,
    sequence_number BIGINT      NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT uq_account_snapshot UNIQUE (account_id, sequence_number)
    );

-- =============================================
-- INDEXES
-- Every index has a reason. Don't add indexes "just in case."
-- =============================================
CREATE INDEX IF NOT EXISTS idx_events_account_id
    ON account_events(account_id);
CREATE INDEX IF NOT EXISTS idx_events_transaction_id
    ON account_events(transaction_id);
CREATE INDEX IF NOT EXISTS idx_events_idempotency
    ON account_events(idempotency_key);
CREATE INDEX IF NOT EXISTS idx_events_account_seq
    ON account_events(account_id, sequence_number);

-- Update the CHECK constraint to include EXTERNAL
ALTER TABLE accounts DROP CONSTRAINT IF EXISTS chk_account_type;
ALTER TABLE accounts ADD CONSTRAINT chk_account_type
    CHECK (account_type IN ('CHECKING', 'SAVINGS', 'EXTERNAL'));

-- Insert the EXTERNAL account (idempotent — safe to re-run)
INSERT INTO accounts (account_id, owner_name, account_type, currency,
                      overdraft_enabled, current_version, created_at)
VALUES (
           '00000000-0000-0000-0000-000000000000',
           'EXTERNAL LEDGER ACCOUNT',
           'EXTERNAL',
           'USD',
           TRUE,   -- external can go negative (it represents liabilities)
           0,
           NOW()
       )
    ON CONFLICT (account_id) DO NOTHING;

-- =============================================
-- TRANSACTION VIEW (CQRS Read Model)
-- Denormalized projection of events, optimized for queries.
-- This table is DERIVED from account_events — never written to directly
-- by user code. Only the projection handler updates it.
-- =============================================
CREATE TABLE IF NOT EXISTS transaction_view (
                                                view_id             BIGSERIAL    PRIMARY KEY,
                                                event_id            BIGINT       NOT NULL UNIQUE,  -- links back to source event
                                                account_id          UUID         NOT NULL,
                                                transaction_id      UUID         NOT NULL,
                                                event_type          VARCHAR(50)  NOT NULL,
    entry_type          VARCHAR(10)  NOT NULL,
    amount              NUMERIC(19,4) NOT NULL,
    balance_after       NUMERIC(19,4) NOT NULL,
    counterparty_account_id UUID,                       -- denormalized from event_data
    description         VARCHAR(500),
    created_at          TIMESTAMPTZ  NOT NULL,
    owner_name          VARCHAR(255) NOT NULL           -- denormalized from accounts
    );

CREATE INDEX IF NOT EXISTS idx_view_account_created
    ON transaction_view(account_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_view_transaction_id
    ON transaction_view(transaction_id);
CREATE INDEX IF NOT EXISTS idx_view_event_type
    ON transaction_view(event_type, created_at DESC);