package com.ledger.account.controller;

import com.ledger.account.domain.Transaction;
import com.ledger.account.dto.AccountResponse;
import com.ledger.account.dto.BalanceResponse;
import com.ledger.account.dto.TransactionRequest;
import com.ledger.account.repository.TransactionRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final TransactionRepository transactionRepository;

    public AccountController(TransactionRepository transactionRepository) {
        this.transactionRepository = transactionRepository;
    }

    /**
     * Applies a transaction to an account.
     * Enforces idempotency at the database and application levels.
     */
    @PostMapping("/{accountId}/transactions")
    @Transactional
    public ResponseEntity<?> applyTransaction(
            @PathVariable String accountId,
            @RequestBody TransactionRequest request) {

        // Idempotency Check: Verify if eventId has already been processed
        List<Transaction> existingTransactions = transactionRepository.findByAccountId(accountId);
        
        for (Transaction tx : existingTransactions) {
            if (tx.getEventId().equals(request.eventId())) {
                // Return original transaction with 200 OK (no duplicate state changes)
                return ResponseEntity.ok(tx);
            }
        }

        // Map DTO to Entity
        Transaction transaction = new Transaction();
        transaction.setEventId(request.eventId());
        transaction.setAccountId(accountId);
        transaction.setType(request.type().toUpperCase());
        transaction.setAmount(request.amount());
        transaction.setCurrency(request.currency());
        transaction.setEventTimestamp(request.eventTimestamp());
        transaction.setAppliedTimestamp(Instant.now());

        // Save transaction to local H2 DB
        Transaction savedTransaction = transactionRepository.save(transaction);
        return ResponseEntity.status(HttpStatus.CREATED).body(savedTransaction);
    }

    /**
     * Gets the current balance for an account.
     * Net balance = sum of CREDITs - sum of DEBITs.
     */
    @GetMapping("/{accountId}/balance")
    public ResponseEntity<BalanceResponse> getBalance(@PathVariable String accountId) {
        List<Transaction> transactions = transactionRepository.findByAccountId(accountId);
        
        BigDecimal balance = calculateNetBalance(transactions);
        String currency = transactions.isEmpty() ? "USD" : transactions.get(0).getCurrency();

        return ResponseEntity.ok(new BalanceResponse(accountId, balance, currency));
    }

    /**
     * Gets account details and recent transactions.
     */
    @GetMapping("/{accountId}")
    public ResponseEntity<AccountResponse> getAccountDetails(@PathVariable String accountId) {
        List<Transaction> transactions = transactionRepository.findByAccountId(accountId);
        
        BigDecimal balance = calculateNetBalance(transactions);
        String currency = transactions.isEmpty() ? "USD" : transactions.get(0).getCurrency();

        return ResponseEntity.ok(new AccountResponse(accountId, balance, currency, transactions));
    }

    /**
     * Helper method to compute net balance.
     */
    private BigDecimal calculateNetBalance(List<Transaction> transactions) {
        BigDecimal balance = BigDecimal.ZERO;
        for (Transaction tx : transactions) {
            if ("CREDIT".equalsIgnoreCase(tx.getType())) {
                balance = balance.add(tx.getAmount());
            } else if ("DEBIT".equalsIgnoreCase(tx.getType())) {
                balance = balance.subtract(tx.getAmount());
            }
        }
        return balance;
    }
}

