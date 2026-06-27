package com.ameya.accountservice.exception;

/**
 * Thrown when POST /accounts/{accountId}/transactions is called without an
 * Idempotency-Key header. The Gateway always sends this (see
 * AccountServiceFeignClient), so this exception firing in practice means
 * either a non-Gateway caller reached this internal-only endpoint directly,
 * or the Gateway's own header-sending logic regressed - either way, this
 * service refuses to apply a transaction it cannot deduplicate.
 */
public class MissingIdempotencyKeyException extends RuntimeException {
    public MissingIdempotencyKeyException() {
        super("Idempotency-Key header is required");
    }
}