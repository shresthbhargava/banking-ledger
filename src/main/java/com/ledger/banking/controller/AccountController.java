package com.ledger.banking.controller;

import com.ledger.banking.domain.model.*;
import com.ledger.banking.service.AccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService;

    @PostMapping
    public ResponseEntity<AccountResponse> createAccount(
            @Valid @RequestBody CreateAccountRequest request) {
        Account account = accountService.createAccount(
                request.ownerName(),
                request.accountType(),
                request.currency(),
                Boolean.TRUE.equals(request.overdraftEnabled())   // missing means false, not a 500
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(AccountResponse.from(account));
    }

    @GetMapping("/{accountId}")
    public ResponseEntity<AccountResponse> getAccount(@PathVariable UUID accountId) {
        Account account = accountService.getAccount(accountId);
        return ResponseEntity.ok(AccountResponse.from(account));
    }

    // --- DTOs as inner records ---
    public record CreateAccountRequest(
            @NotBlank @Size(max = 255) String ownerName,
            @NotNull AccountType accountType,
            @NotNull Currency currency,
            Boolean overdraftEnabled
    ) {}

    public record AccountResponse(
            UUID accountId,
            String ownerName,
            AccountType accountType,
            Currency currency,
            Boolean overdraftEnabled,
            String createdAt
    ) {
        public static AccountResponse from(Account account) {
            return new AccountResponse(
                    account.getAccountId(),
                    account.getOwnerName(),
                    account.getAccountType(),
                    account.getCurrency(),
                    account.getOverdraftEnabled(),
                    account.getCreatedAt().toString()
            );
        }
    }
}