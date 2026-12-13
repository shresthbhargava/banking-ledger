-- =============================================
-- ONE EXTERNAL ACCOUNT PER CURRENCY
-- A double-entry pair must be in one currency, so an INR deposit needs an
-- INR counterpart. The USD account from V1 keeps its id.
-- =============================================
INSERT INTO accounts (account_id, owner_name, account_type, currency,
                      overdraft_enabled, current_version, created_at)
VALUES
    ('00000000-0000-0000-0000-000000000001', 'EXTERNAL LEDGER ACCOUNT (EUR)', 'EXTERNAL', 'EUR', TRUE, 0, NOW()),
    ('00000000-0000-0000-0000-000000000002', 'EXTERNAL LEDGER ACCOUNT (INR)', 'EXTERNAL', 'INR', TRUE, 0, NOW()),
    ('00000000-0000-0000-0000-000000000003', 'EXTERNAL LEDGER ACCOUNT (GBP)', 'EXTERNAL', 'GBP', TRUE, 0, NOW())
ON CONFLICT (account_id) DO NOTHING;

UPDATE accounts SET owner_name = 'EXTERNAL LEDGER ACCOUNT (USD)'
WHERE account_id = '00000000-0000-0000-0000-000000000000';

ALTER TABLE accounts DROP CONSTRAINT IF EXISTS chk_currency;
ALTER TABLE accounts ADD CONSTRAINT chk_currency
    CHECK (currency IN ('USD', 'EUR', 'INR', 'GBP'));

-- An amount is always positive; the entry type says which way it moves.
ALTER TABLE account_events DROP CONSTRAINT IF EXISTS chk_amount_positive;
ALTER TABLE account_events ADD CONSTRAINT chk_amount_positive CHECK (amount > 0);

-- Already covered by the UNIQUE constraints' own indexes.
DROP INDEX IF EXISTS idx_events_idempotency;
DROP INDEX IF EXISTS idx_events_account_seq;

-- =============================================
-- TRANSACTIONAL OUTBOX
-- Written in the same transaction as each event; a poller publishes unsent
-- rows to Kafka and stamps published_at. No foreign key, so the outbox can be
-- pruned without touching the event store.
-- =============================================
CREATE TABLE IF NOT EXISTS ledger_outbox (
    id            BIGSERIAL    PRIMARY KEY,
    event_id      BIGINT       NOT NULL UNIQUE,
    topic         VARCHAR(255) NOT NULL,
    message_key   VARCHAR(255) NOT NULL,
    payload       TEXT         NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at  TIMESTAMPTZ
);

-- Small partial index: only rows still waiting to be sent.
CREATE INDEX IF NOT EXISTS idx_outbox_unpublished
    ON ledger_outbox (id) WHERE published_at IS NULL;

-- Events written before the outbox existed are published once, as a backfill.
INSERT INTO ledger_outbox (event_id, topic, message_key, payload, created_at)
SELECT e.event_id,
       'ledger-events',
       e.account_id::text,
       json_build_object(
           'eventId', e.event_id,
           'accountId', e.account_id,
           'transactionId', e.transaction_id,
           'eventType', e.event_type,
           'entryType', e.entry_type,
           'amount', e.amount::text,
           'balanceAfter', e.balance_after::text,
           'sequenceNumber', e.sequence_number,
           'createdAt', e.created_at,
           'data', e.event_data
       )::text,
       e.created_at
FROM account_events e
ON CONFLICT (event_id) DO NOTHING;
