package com.ledger.banking;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Resets the test database between tests.
 *
 * Deleting only account_events (what the tests did before) left snapshots,
 * read-model rows and accounts behind, and it is an UPDATE/DELETE on a table
 * the design calls append-only. Tests own their whole database instead.
 */
public final class TestDatabase {

    private TestDatabase() {}

    public static void reset(JdbcTemplate jdbc) {
        jdbc.execute("TRUNCATE account_events, account_snapshots, transaction_view, ledger_outbox RESTART IDENTITY");
        jdbc.execute("DELETE FROM accounts WHERE account_type <> 'EXTERNAL'");
    }
}
