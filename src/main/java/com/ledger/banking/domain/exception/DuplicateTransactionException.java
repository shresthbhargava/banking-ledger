package com.ledger.banking.domain.exception;

/**
 * Thrown when an idempotency key that was already used is sent again with a
 * DIFFERENT request (another account, amount or operation).
 *
 * A retry of the SAME request is not an error: it returns the original result.
 */
public class DuplicateTransactionException extends RuntimeException {
    public DuplicateTransactionException(String message) { super(message); }
}
