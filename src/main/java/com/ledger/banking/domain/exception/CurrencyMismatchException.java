package com.ledger.banking.domain.exception;

/** Thrown when a transfer would move money between accounts in different currencies. */
public class CurrencyMismatchException extends RuntimeException {
    public CurrencyMismatchException(String message) { super(message); }
}
