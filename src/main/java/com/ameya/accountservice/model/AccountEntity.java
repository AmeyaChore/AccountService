package com.ameya.accountservice.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Deliberately thin: this service has no account-creation endpoint in the
 * spec, so an AccountEntity row is created implicitly the first time a
 * transaction is applied to a previously-unseen accountId (see
 * AccountService.applyTransaction). Balance is NOT a field here - see
 * TransactionEntity's Javadoc for why it's always computed on demand
 * instead of stored.
 */
@Entity
@Table(name = "accounts")
public class AccountEntity {

    @Id
    private String accountId;

    @Column(nullable = false)
    private Instant createdAt;

    protected AccountEntity() {
        // JPA
    }

    public AccountEntity(String accountId, Instant createdAt) {
        this.accountId = accountId;
        this.createdAt = createdAt;
    }

    public String getAccountId() { return accountId; }
    public Instant getCreatedAt() { return createdAt; }
}