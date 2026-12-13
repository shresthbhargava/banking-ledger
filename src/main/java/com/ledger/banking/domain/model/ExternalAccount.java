package com.ledger.banking.domain.model;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * EXTERNAL accounts are the counterpart for deposits and withdrawals.
 * They represent money entering or leaving the ledger.
 *
 * There is one EXTERNAL account per currency, because a double-entry pair must
 * be in a single currency: an INR deposit cannot be balanced by a USD entry.
 *
 * A customer deposit credits the customer and debits EXTERNAL; a withdrawal
 * does the reverse. An EXTERNAL balance is therefore negative when deposits
 * exceed withdrawals: it is what the ledger owes its customers.
 *
 * The UUIDs are fixed and seeded by the Flyway migrations
 * (V1 for USD, V2 for the others).
 */
public final class ExternalAccount {

    /** The original USD external account; kept so existing data stays valid. */
    public static final UUID USD = UUID.fromString("00000000-0000-0000-0000-000000000000");
    public static final UUID EUR = UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final UUID INR = UUID.fromString("00000000-0000-0000-0000-000000000002");
    public static final UUID GBP = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private static final Map<Currency, UUID> BY_CURRENCY = new EnumMap<>(Map.of(
            Currency.USD, USD,
            Currency.EUR, EUR,
            Currency.INR, INR,
            Currency.GBP, GBP
    ));

    private ExternalAccount() {
        throw new UnsupportedOperationException("Constants class");
    }

    /** The EXTERNAL account that balances operations in the given currency. */
    public static UUID idFor(Currency currency) {
        UUID id = BY_CURRENCY.get(currency);
        if (id == null) {
            throw new IllegalStateException("No EXTERNAL account configured for " + currency);
        }
        return id;
    }

    public static boolean isExternal(UUID accountId) {
        return BY_CURRENCY.containsValue(accountId);
    }
}
