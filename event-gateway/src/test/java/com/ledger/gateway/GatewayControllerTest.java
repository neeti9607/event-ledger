package com.ledger.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ledger.gateway.client.AccountServiceClient;
import com.ledger.gateway.dto.EventRequest;
import com.ledger.gateway.repository.EventRepository;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Tests for the Event Gateway controller.
 * Covers: validation, idempotency, out-of-order event ordering,
 * graceful degradation, and circuit breaker behavior.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GatewayControllerTest {

    static {
        System.setProperty("net.bytebuddy.experimental", "true");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EventRepository eventRepository;

    @MockBean
    private AccountServiceClient accountServiceClient;

    @BeforeEach
    void setUp() {
        eventRepository.deleteAll();
        // Default: Account Service calls succeed
        when(accountServiceClient.applyTransaction(anyString(), any(EventRequest.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.CREATED));
    }

    // =========================================================================
    // VALIDATION TESTS
    // =========================================================================

    @Nested
    @DisplayName("Validation Tests")
    class ValidationTests {

        @Test
        @DisplayName("Should reject event with missing eventId")
        void testMissingEventId() throws Exception {
            String json = """
                {
                    "accountId": "acct-1",
                    "type": "CREDIT",
                    "amount": 100.00,
                    "currency": "USD",
                    "eventTimestamp": "2026-06-15T10:00:00Z"
                }
                """;

            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("eventId is required"));
        }

        @Test
        @DisplayName("Should reject event with invalid type (not CREDIT or DEBIT)")
        void testInvalidType() throws Exception {
            String json = """
                {
                    "eventId": "evt-bad-type",
                    "accountId": "acct-1",
                    "type": "REFUND",
                    "amount": 100.00,
                    "currency": "USD",
                    "eventTimestamp": "2026-06-15T10:00:00Z"
                }
                """;

            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("type must be either 'CREDIT' or 'DEBIT'"));
        }

        @Test
        @DisplayName("Should reject event with zero amount")
        void testZeroAmount() throws Exception {
            String json = """
                {
                    "eventId": "evt-zero",
                    "accountId": "acct-1",
                    "type": "CREDIT",
                    "amount": 0,
                    "currency": "USD",
                    "eventTimestamp": "2026-06-15T10:00:00Z"
                }
                """;

            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("amount must be greater than 0"));
        }

        @Test
        @DisplayName("Should reject event with negative amount")
        void testNegativeAmount() throws Exception {
            String json = """
                {
                    "eventId": "evt-neg",
                    "accountId": "acct-1",
                    "type": "CREDIT",
                    "amount": -50.00,
                    "currency": "USD",
                    "eventTimestamp": "2026-06-15T10:00:00Z"
                }
                """;

            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("amount must be greater than 0"));
        }
    }

    // =========================================================================
    // IDEMPOTENCY TESTS
    // =========================================================================

    @Nested
    @DisplayName("Idempotency Tests")
    class IdempotencyTests {

        @Test
        @DisplayName("First submission should return 201 Created")
        void testFirstSubmissionReturns201() throws Exception {
            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-new", "acct-1", "CREDIT", "100.00")))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.eventId").value("evt-new"));
        }

        @Test
        @DisplayName("Duplicate eventId should return 200 OK with original event")
        void testDuplicateReturnsOriginal() throws Exception {
            // First submission
            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-dup", "acct-1", "CREDIT", "100.00")))
                    .andExpect(status().isCreated());

            // Duplicate submission
            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-dup", "acct-1", "CREDIT", "100.00")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.eventId").value("evt-dup"));

            // Account Service should have been called only once
            verify(accountServiceClient, times(1)).applyTransaction(eq("acct-1"), any(EventRequest.class));
        }
    }

    // =========================================================================
    // OUT-OF-ORDER EVENT LISTING TEST
    // =========================================================================

    @Nested
    @DisplayName("Out-of-Order Tests")
    class OutOfOrderTests {

        @Test
        @DisplayName("Events should be returned sorted by eventTimestamp, not insertion order")
        void testEventsReturnedInChronologicalOrder() throws Exception {
            // Insert events out of order: Wednesday first, then Monday
            String wednesdayEvent = buildEventJsonWithTimestamp(
                    "evt-wed", "acct-sort", "CREDIT", "100.00", "2026-06-18T10:00:00Z");
            String mondayEvent = buildEventJsonWithTimestamp(
                    "evt-mon", "acct-sort", "DEBIT", "50.00", "2026-06-16T10:00:00Z");

            mockMvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON).content(wednesdayEvent))
                    .andExpect(status().isCreated());
            mockMvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON).content(mondayEvent))
                    .andExpect(status().isCreated());

            // Query should return Monday before Wednesday
            mockMvc.perform(get("/events").param("account", "acct-sort"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(2)))
                    .andExpect(jsonPath("$[0].eventId").value("evt-mon"))
                    .andExpect(jsonPath("$[1].eventId").value("evt-wed"));
        }
    }

    // =========================================================================
    // GRACEFUL DEGRADATION & RESILIENCY TESTS
    // =========================================================================

    @Nested
    @DisplayName("Resiliency Tests")
    class ResiliencyTests {

        @Test
        @DisplayName("POST /events should return 503 when Account Service is unreachable")
        void testServiceUnavailable() throws Exception {
            // Simulate Account Service being down
            when(accountServiceClient.applyTransaction(anyString(), any(EventRequest.class)))
                    .thenThrow(new ResourceAccessException("Connection refused"));

            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-fail", "acct-1", "CREDIT", "100.00")))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error").value("Service Unavailable"));
        }

        @Test
        @DisplayName("POST /events should return 503 when Circuit Breaker is OPEN")
        void testCircuitBreakerOpen() throws Exception {
            // Simulate Circuit Breaker being open
            io.github.resilience4j.circuitbreaker.CircuitBreaker cb = 
                    io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("accountService");
            when(accountServiceClient.applyTransaction(anyString(), any(EventRequest.class)))
                    .thenThrow(CallNotPermittedException.createCallNotPermittedException(cb));

            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-cb", "acct-1", "CREDIT", "100.00")))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.message", containsString("Circuit Breaker")));
        }

        @Test
        @DisplayName("GET /events/{id} should work even when Account Service is down")
        void testGetEventWorksWhenAccountServiceDown() throws Exception {
            // First, submit an event successfully
            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-offline", "acct-1", "CREDIT", "100.00")))
                    .andExpect(status().isCreated());

            // Now simulate Account Service being down
            when(accountServiceClient.applyTransaction(anyString(), any(EventRequest.class)))
                    .thenThrow(new ResourceAccessException("Connection refused"));

            // GET should still work — it only reads from the local gateway DB
            mockMvc.perform(get("/events/evt-offline"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.eventId").value("evt-offline"));
        }

        @Test
        @DisplayName("GET /events?account= should work even when Account Service is down")
        void testListEventsWorksWhenAccountServiceDown() throws Exception {
            // Submit an event successfully
            mockMvc.perform(post("/events")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(buildEventJson("evt-list", "acct-offline", "CREDIT", "100.00")))
                    .andExpect(status().isCreated());

            // Simulate Account Service being down
            when(accountServiceClient.applyTransaction(anyString(), any(EventRequest.class)))
                    .thenThrow(new ResourceAccessException("Connection refused"));

            // List should still work
            mockMvc.perform(get("/events").param("account", "acct-offline"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)));
        }
    }

    // =========================================================================
    // HEALTH CHECK TEST
    // =========================================================================

    @Test
    @DisplayName("Health endpoint should return UP")
    void testHealthCheck() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    // =========================================================================
    // HELPER METHODS
    // =========================================================================

    private String buildEventJson(String eventId, String accountId, String type, String amount) throws Exception {
        return buildEventJsonWithTimestamp(eventId, accountId, type, amount, Instant.now().toString());
    }

    private String buildEventJsonWithTimestamp(String eventId, String accountId, String type,
                                               String amount, String timestamp) throws Exception {
        return String.format("""
                {
                    "eventId": "%s",
                    "accountId": "%s",
                    "type": "%s",
                    "amount": %s,
                    "currency": "USD",
                    "eventTimestamp": "%s"
                }
                """, eventId, accountId, type, amount, timestamp);
    }
}
