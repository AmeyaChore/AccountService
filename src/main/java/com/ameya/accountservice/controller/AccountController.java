package com.ameya.accountservice.controller;

import com.ameya.accountservice.dto.AccountDetailsResponse;
import com.ameya.accountservice.dto.TransactionRequest;
import com.ameya.accountservice.dto.TransactionResponse;
import com.ameya.accountservice.exception.AccountNotFoundException;
import com.ameya.accountservice.exception.MissingIdempotencyKeyException;
import com.ameya.accountservice.model.AccountEntity;
import com.ameya.accountservice.model.TransactionResult;
import com.ameya.accountservice.service.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * Internal API - only called by the Event Gateway, never exposed to
 * external clients (per the spec). No rate limiting/public-facing
 * concerns here; resiliency for THIS service being slow/unavailable is
 * the Gateway's responsibility (circuit breaker/retry/bulkhead live there).
 */
@RestController
@RequestMapping("/accounts")
@Tag(name = "Accounts", description = "Manages account state - balances, transaction history, account-level queries. Internal only, called by the Event Gateway.")
public class AccountController {

    private static final Logger log = LoggerFactory.getLogger(AccountController.class);

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/{accountId}/transactions")
    @Operation(
            summary = "Apply a transaction to an account",
            description = """
                    Creates the account implicitly if this is its first transaction. \
                    Idempotent on the Idempotency-Key header: a repeat submission with the \
                    SAME key returns the original transaction (200), never re-applying the \
                    money movement."""
    )
    @ApiResponse(responseCode = "201", description = "New transaction applied; account created implicitly if this was its first transaction")
    @ApiResponse(responseCode = "200", description = "Idempotent replay - same Idempotency-Key as a prior submission")
    @ApiResponse(responseCode = "400", description = "Missing/blank Idempotency-Key header, or validation failure on the request body")
    public ResponseEntity<TransactionResponse> applyTransaction(
            @PathVariable("accountId") String accountId,
            @RequestHeader(value = "Idempotency-Key", required = true) String idempotencyKeyHeader,
            @Valid @RequestBody TransactionRequest request) {

        // Idempotency-Key is the contract with the Gateway (see
        // AccountServiceFeignClient on the Gateway side), but fall back to
        // requiring it explicitly rather than silently proceeding without
        // an idempotency guarantee if it's ever missing.
        if (idempotencyKeyHeader == null || idempotencyKeyHeader.isBlank()) {
            throw new MissingIdempotencyKeyException();
        }

        log.info("Applying transaction eventId={} accountId={} type={} amount={}",
                idempotencyKeyHeader, accountId, request.type(), request.amount());

        TransactionResult result = accountService.applyTransaction(accountId, idempotencyKeyHeader, request);
        TransactionResponse response = TransactionResponse.from(result.transaction());

        return result.wasNewlyCreated()
                ? ResponseEntity.status(201).body(response)
                : ResponseEntity.ok(response); // idempotent replay -> 200, not a fresh 201
    }

    @GetMapping("/{accountId}/balance")
    @Operation(summary = "Get an account's current balance",
            description = "Computed fresh on every call (sum of CREDITs minus sum of DEBITs) - never read from a stored running total.")
    @ApiResponse(responseCode = "200", description = "Balance returned")
    @ApiResponse(responseCode = "404", description = "No account exists with this ID")
    public ResponseEntity<BalanceResponse> getBalance(@PathVariable("accountId") String accountId) {

        accountService.accountExists(accountId);
        BigDecimal balance = accountService.getBalance(accountId);
        return ResponseEntity.ok(new BalanceResponse(accountId, balance));
    }

    @GetMapping("/{accountId}")
    @Operation(summary = "Get account details and recent transactions",
            description = "Returns account metadata, current balance, and the 10 most recent transactions, newest first.")
    @ApiResponse(responseCode = "200", description = "Account details returned")
    @ApiResponse(responseCode = "404", description = "No account exists with this ID")
    public ResponseEntity<AccountDetailsResponse> getAccount(@PathVariable("accountId") String accountId) {
        AccountEntity account = accountService.getAccount(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));

        BigDecimal balance = accountService.getBalance(accountId);

        List<TransactionResponse> recent = accountService
                .getRecentTransactions(accountId, PageRequest.of(0, 10, Sort.by("transactionTimestamp").descending()))
                .map(TransactionResponse::from)
                .getContent();

        return ResponseEntity.ok(new AccountDetailsResponse(
                account.getAccountId(), account.getCreatedAt(), balance, recent));
    }

    @GetMapping("/health")
    @Operation(summary = "Health check", description = "Note: prefer /actuator/health, which includes DB connectivity status. This endpoint is a minimal liveness check only.")
    @ApiResponse(responseCode = "200", description = "Service is up")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("Application is UP");
    }

    /** Small inline response shape - not worth a separate top-level DTO file for one field pair. */
    public record BalanceResponse(String accountId, BigDecimal balance) {}
}