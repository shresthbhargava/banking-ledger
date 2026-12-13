# Banking Ledger

An event-sourced, double-entry ledger in Java 21, Spring Boot 4 and PostgreSQL.
It handles deposits, withdrawals and transfers so that money is never created
or lost: not under concurrent requests, not when a client retries, and not when
Kafka is down.

## How a transfer works

```
POST /api/accounts/{from}/transfers  {toAccountId, amount, idempotencyKey}
        |
        v
 one database transaction ----------------------------------------------
 | 1. validate input                                                   |
 | 2. SELECT ... FOR UPDATE both accounts, in sorted UUID order        |
 | 3. idempotency key seen before? -> return the original result      |
 | 4. same currency? enough funds?                                     |
 | 5. append TRANSFER_DEBITED + TRANSFER_CREDITED  (account_events)    |
 |    + one transaction_view row per event          (read model)       |
 |    + one ledger_outbox row per event             (for Kafka)        |
 -----------------------------------------------------------------------
        |
        v   every second, separately
 outbox poller -> Kafka topic "ledger-events" -> marks rows published
```

## Design decisions

| Decision | Why | Trade-off |
| --- | --- | --- |
| Append-only event log is the source of truth | Full audit trail; any balance can be recomputed and checked | Reads replay events (snapshots every 100 events bound this) |
| Every operation writes a DEBIT and a CREDIT | Total debits always equal total credits; tests check it across the whole ledger | Deposits and withdrawals need an EXTERNAL counterpart account |
| One EXTERNAL account per currency | A double-entry pair must be in one currency | All deposits/withdrawals in one currency queue on that row's lock |
| Pessimistic row locks, taken in sorted order | No lost updates; sorted order makes deadlocks impossible | Writes to the same account are serialized |
| Write path reads the last event's `balance_after` | O(1) under the lock instead of replaying history | Relies on the lock; the read path still replays and verifies |
| Idempotency key checked after locking | Concurrent retries queue on the lock, so exactly one applies and the rest get the original result | The key must be unique across all operations |
| Transactional outbox for Kafka | Event and outbox row commit together, so a crash or a Kafka outage can't lose an event | At-least-once delivery: consumers must deduplicate on `eventId` |
| Read model updated in the same transaction | `transaction_view` can never drift from the events | Slightly longer write transactions |
| Flyway migrations, `ddl-auto: validate` | Schema changes are versioned and reviewable | — |

## Guarantees and how they are tested

- **No lost updates:** 50 concurrent deposits on one account all land (`ConcurrencyTest`).
- **No deadlocks:** 100 concurrent transfers in both directions all succeed (`ConcurrencyTest`).
- **Exactly-once effect per key:** 20 concurrent requests with one key move the money once; all 20 receive the same result (`ConcurrencyTest`).
- **Retries vs. reuse:** a retry returns the original result; the same key with a different request is rejected with 422 (`LedgerServiceIntegrationTest`, `DoubleEntryInvariantTest`).
- **Double entry:** total debits equal total credits across the ledger, in every currency (`DoubleEntryInvariantTest`).
- **No cross-currency transfers** (`DoubleEntryInvariantTest`).
- **Outbox:** written atomically with events, nothing written for a rejected operation, rows marked sent only after Kafka acknowledges (`OutboxIntegrationTest`).

## Run it

Requirements: Java 21 and Docker.

```bash
docker compose up -d                 # PostgreSQL 16 + Kafka
./mvnw spring-boot:run               # Flyway creates the schema on startup
./mvnw test                          # needs the ledger_test_db database
```

`docker compose` creates `ledger_test_db` the first time the Postgres volume is
created. If your volume already existed, create it once:

```bash
docker compose exec postgres psql -U ledger_user -d ledger_db -c "CREATE DATABASE ledger_test_db"
```

## API

| Method | Path | Body |
| --- | --- | --- |
| POST | `/api/accounts` | `{ownerName, accountType: CHECKING\|SAVINGS, currency: USD\|EUR\|INR\|GBP, overdraftEnabled}` |
| GET | `/api/accounts/{id}` | |
| POST | `/api/accounts/{id}/deposit` | `{amount, idempotencyKey}` |
| POST | `/api/accounts/{id}/withdraw` | `{amount, idempotencyKey}` |
| POST | `/api/accounts/{id}/transfers` | `{toAccountId, amount, idempotencyKey}` |
| GET | `/api/accounts/{id}/balance` | |
| GET | `/api/accounts/{id}/transactions` | full event history |
| GET | `/api/accounts/{id}/transactions/paged?page=0&size=20` | read model, newest first |

Errors: 400 invalid input, 404 unknown account, 409 conflicting concurrent
request (safe to retry), 422 insufficient funds, currency mismatch, or an
idempotency key reused for a different request. Write responses include
`replayed: true` when they return a stored result.

## Known limitations

- **No authentication or authorization.** Any caller can move money from any account. A real service would add Spring Security and check that the caller owns the source account.
- **One EXTERNAL row per currency is a hotspot.** All deposits and withdrawals in a currency are serialized on it. Splitting it into several sub-accounts, or not keeping a running balance for EXTERNAL, would remove this.
- **No currency conversion.** Cross-currency transfers are rejected rather than converted.
- **The outbox is never pruned.** Published rows could be deleted by a scheduled job.
- **Tests use a local PostgreSQL**, not Testcontainers.
