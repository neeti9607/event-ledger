package com.ledger.account;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ledger.account.dto.TransactionRequest;
import com.ledger.account.repository.TransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Tests for the Account Service controller.
 * Covers: balance computation, idempotency at the service level,
 * and account details retrieval.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AccountControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TransactionRepository transactionRepository;

    @BeforeEach
    void setUp() {
        // Clear database before each test to ensure isolation
        transactionRepository.deleteAll();
    }

    // =========================================================================
    // BALANCE COMPUTATION TESTS
    // =========================================================================

    @Test
    @DisplayName("Balance should be zero for a new account with no transactions")
    void testBalanceForNewAccount() throws Exception {
        mockMvc.perform(get("/accounts/acct-new/balance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value("acct-new"))
                .andExpect(jsonPath("$.balance").value(0));
    }

    @Test
    @DisplayName("Balance should equal a single CREDIT amount")
    void testBalanceAfterSingleCredit() throws Exception {
        postTransaction("acct-100", "evt-c1", "CREDIT", "250.00");

        mockMvc.perform(get("/accounts/acct-100/balance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(250.00));
    }

    @Test
    @DisplayName("Net balance = sum(CREDITs) - sum(DEBITs)")
    void testNetBalanceCalculation() throws Exception {
        postTransaction("acct-200", "evt-c1", "CREDIT", "500.00");
        postTransaction("acct-200", "evt-d1", "DEBIT", "150.00");
        postTransaction("acct-200", "evt-c2", "CREDIT", "100.00");

        // Expected: 500 - 150 + 100 = 450
        mockMvc.perform(get("/accounts/acct-200/balance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(450.00));
    }

    // =========================================================================
    // IDEMPOTENCY TESTS
    // =========================================================================

    @Test
    @DisplayName("Duplicate eventId should not change the balance (idempotency)")
    void testIdempotency() throws Exception {
        // First submission
        postTransaction("acct-300", "evt-dup", "CREDIT", "100.00");

        // Duplicate submission with same eventId
        postTransaction("acct-300", "evt-dup", "CREDIT", "100.00");

        // Balance should still be 100, not 200
        mockMvc.perform(get("/accounts/acct-300/balance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(100.00));
    }

    @Test
    @DisplayName("Duplicate submission should return 200 OK (not 201 Created)")
    void testDuplicateReturnsOk() throws Exception {
        // First submission - should return 201 Created
        mockMvc.perform(post("/accounts/acct-400/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(buildTransactionJson("evt-first", "CREDIT", "50.00")))
                .andExpect(status().isCreated());

        // Duplicate - should return 200 OK
        mockMvc.perform(post("/accounts/acct-400/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(buildTransactionJson("evt-first", "CREDIT", "50.00")))
                .andExpect(status().isOk());
    }

    // =========================================================================
    // ACCOUNT DETAILS TEST
    // =========================================================================

    @Test
    @DisplayName("GET /accounts/{id} should return balance and transactions list")
    void testGetAccountDetails() throws Exception {
        postTransaction("acct-500", "evt-a", "CREDIT", "200.00");
        postTransaction("acct-500", "evt-b", "DEBIT", "50.00");

        mockMvc.perform(get("/accounts/acct-500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value("acct-500"))
                .andExpect(jsonPath("$.balance").value(150.00))
                .andExpect(jsonPath("$.transactions", hasSize(2)));
    }

    // =========================================================================
    // HEALTH CHECK TEST
    // =========================================================================

    @Test
    @DisplayName("Health endpoint should return UP status")
    void testHealthCheck() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    // =========================================================================
    // HELPER METHODS
    // =========================================================================

    private void postTransaction(String accountId, String eventId, String type, String amount) throws Exception {
        mockMvc.perform(post("/accounts/" + accountId + "/transactions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(buildTransactionJson(eventId, type, amount)));
    }

    private String buildTransactionJson(String eventId, String type, String amount) throws Exception {
        TransactionRequest request = new TransactionRequest(
                eventId, type, new BigDecimal(amount), "USD", Instant.now()
        );
        return objectMapper.writeValueAsString(request);
    }
}
