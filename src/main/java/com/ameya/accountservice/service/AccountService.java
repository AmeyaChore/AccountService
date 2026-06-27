package com.ameya.accountservice.service;

import com.ameya.accountservice.dto.TransactionRequest;
import com.ameya.accountservice.exception.AccountNotFoundException;
import com.ameya.accountservice.model.AccountEntity;
import com.ameya.accountservice.model.TransactionEntity;
import com.ameya.accountservice.model.TransactionResult;
import com.ameya.accountservice.repository.AccountRepository;
import com.ameya.accountservice.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;

    public AccountService(AccountRepository accountRepository, TransactionRepository transactionRepository) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
    }

    /**
     * Applies a transaction to an account, creating the account implicitly
     * if this is the first time it's been seen (no separate account-creation
     * endpoint exists in the spec).
     *
     * Idempotency: eventId (passed as the Idempotency-Key header by the
     * Gateway) is the transaction's primary key. A duplicate submission
     * with the SAME eventId returns the original row, wasNewlyCreated=false,
     * WITHOUT re-applying anything - this is what makes it safe for the
     * Gateway to retry a call whose acknowledgment was lost: the Account
     * Service had already in fact applied it, and the retry becomes a
     * no-op rather than a double-application of the same money movement.
     *
     * @Transactional ensures the implicit account-creation and the
     * transaction insert happen atomically - if the insert fails (e.g. a
     * concurrent duplicate eventId), the account-creation half doesn't get
     * orphaned/left half-done.
     */
    @Transactional
    public TransactionResult applyTransaction(String accountId, String eventId, TransactionRequest request) {

        return transactionRepository.findById(eventId)
                .map(existing -> handleExistingTransaction(existing, accountId, request))
                .orElseGet(() -> handleNewTransaction(accountId, eventId, request));
    }

    private TransactionResult handleExistingTransaction(TransactionEntity existing, String accountId,
                                                        TransactionRequest request) {
        // Same eventId seen before - idempotent replay. Unlike the Gateway's
        // DuplicateEventConflictException (409) on payload mismatch, this
        // service trusts the Gateway's own idempotency check already ran;
        // here the priority is "never double-apply", so a replay is always
        // treated as a no-op rather than re-validated against the new payload.
        log.info("Idempotent replay of eventId {} for account {}, transaction already applied",
                existing.getEventId(), accountId);
        return new TransactionResult(existing, false);
    }

    private TransactionResult handleNewTransaction(String accountId, String eventId, TransactionRequest request) {
        ensureAccountExists(accountId);

        TransactionEntity transaction = new TransactionEntity(
                eventId,
                accountId,
                request.type(),
                request.amount(),
                request.currency(),
                request.eventTimestamp(),
                Instant.now()
        );

        try {
            transactionRepository.save(transaction);
        } catch (DataIntegrityViolationException ex) {

            log.info("Concurrent duplicate insert detected for eventId {} (account {}) - " +
                    "another request won the race, returning its result", eventId, accountId);
            TransactionEntity winner = transactionRepository.findById(eventId)
                    .orElseThrow(() -> ex);
            return new TransactionResult(winner, false);
        }

        log.info("Applied {} of {} {} to account {} (eventId={})",
                request.type(), request.amount(), request.currency(), accountId, eventId);

        return new TransactionResult(transaction, true);
    }

    /**
     * Creates the account row if this accountId has never been seen before.
     * findById + save (rather than a blind save/upsert) is deliberate: it
     * avoids overwriting createdAt on an account that already exists.
     */
    private void ensureAccountExists(String accountId) {
        if (accountRepository.existsById(accountId)) {
            return;
        }
        log.info("First transaction seen for account {}, creating account record", accountId);
        accountRepository.save(new AccountEntity(accountId, Instant.now()));
    }

    public boolean accountExists(String accountId) {
        boolean exists = accountRepository.existsById(accountId);
        if (!exists) {
            throw new AccountNotFoundException(accountId);
        }
        return true;
    }

    public Optional<AccountEntity> getAccount(String accountId) {
        return accountRepository.findById(accountId);
    }

    /**
     * Recent transactions for the account-details endpoint, newest first.
     * Pageable lets the controller cap how many rows come back (e.g. most
     * recent 10) without a separate hardcoded LIMIT anywhere in this class.
     */
    public Page<TransactionEntity> getRecentTransactions(String accountId, Pageable pageable) {
        return transactionRepository.findByAccountIdOrderByTransactionTimestampDesc(accountId, pageable);
    }

    /**
     * Computed fresh on every call via TransactionRepository.computeBalance -
     * never read from a stored running total. See that query's Javadoc for
     * why this is what makes balance correctness independent of arrival order.
     */
    public BigDecimal getBalance(String accountId) {
        return Objects.requireNonNullElse(transactionRepository.computeBalance(accountId), BigDecimal.ZERO);
    }
}