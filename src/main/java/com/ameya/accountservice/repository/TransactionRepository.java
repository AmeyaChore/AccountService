package com.ameya.accountservice.repository;

import com.ameya.accountservice.model.TransactionEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;

public interface TransactionRepository extends JpaRepository<TransactionEntity, String> {

    Page<TransactionEntity> findByAccountIdOrderByTransactionTimestampDesc(String accountId, Pageable pageable);

    /**
     * Computes net balance = sum(CREDIT) - sum(DEBIT) by summing every
     * transaction row for the account, with no dependence on insertion
     * order, arrival order, or any stored running total. This single query
     * IS the mechanism that satisfies "balances must always be correct
     * regardless of arrival order" - addition is commutative, so it
     * doesn't matter what order the underlying rows were written in.
     *
     * CASE WHEN converts each row's signed contribution before SUM(): a
     * CREDIT of 100 contributes +100, a DEBIT of 100 contributes -100.
     * COALESCE handles the zero-transactions case (SUM over no rows is
     * NULL, not 0) so a brand-new account correctly reports zero rather
     * than null.
     */
    @Query("""
            SELECT COALESCE(SUM(
                CASE WHEN t.type = TransactionType.CREDIT
                     THEN t.amount
                     ELSE -t.amount
                END
            ), 0)
            FROM TransactionEntity t
            WHERE t.accountId = :accountId
            """)
    BigDecimal computeBalance(@Param("accountId") String accountId);
}