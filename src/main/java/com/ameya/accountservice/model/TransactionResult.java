package com.ameya.accountservice.model;


public record TransactionResult(TransactionEntity transaction, boolean wasNewlyCreated) {
}