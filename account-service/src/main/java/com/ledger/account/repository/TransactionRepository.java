package com.ledger.account.repository;

import com.ledger.account.domain.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long> {
    boolean existsByEventId(String eventId);
    List<Transaction> findByAccountId(String accountId);
}
