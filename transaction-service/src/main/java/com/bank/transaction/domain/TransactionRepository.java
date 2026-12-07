package com.bank.transaction.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransactionRepository extends JpaRepository<Transaction, UUID> {

    Optional<Transaction> findByIdempotencyKey(String idempotencyKey);

    @Query("select t from Transaction t where t.fromAccountId = :accountId or t.toAccountId = :accountId order by t.createdAt desc")
    List<Transaction> findByAccount(@Param("accountId") UUID accountId);
}
