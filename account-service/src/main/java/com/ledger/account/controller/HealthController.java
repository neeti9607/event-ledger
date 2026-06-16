package com.ledger.account.controller;

import com.ledger.account.repository.TransactionRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    private final TransactionRepository transactionRepository;

    public HealthController(TransactionRepository transactionRepository) {
        this.transactionRepository = transactionRepository;
    }

    /**
     * Health check endpoint verifying database connectivity.
     */
    @GetMapping("/health")
    public ResponseEntity<?> healthCheck() {
        try {
            // Simple query to verify DB connection
            transactionRepository.count();
            return ResponseEntity.ok(new HealthStatus("UP", "Account Service is running and database connection is healthy"));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new HealthStatus("DOWN", "Database connection failed: " + e.getMessage()));
        }
    }

    public static record HealthStatus(String status, String details) {}
}
