package com.ledger.gateway.controller;

import com.ledger.gateway.client.AccountServiceClient;
import com.ledger.gateway.domain.EventRecord;
import com.ledger.gateway.dto.EventRequest;
import com.ledger.gateway.repository.EventRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.HttpStatusCodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@RestController
public class GatewayController {

    private static final Logger logger = LoggerFactory.getLogger(GatewayController.class);

    private final EventRepository eventRepository;
    private final AccountServiceClient accountServiceClient;

    public GatewayController(EventRepository eventRepository, AccountServiceClient accountServiceClient) {
        this.eventRepository = eventRepository;
        this.accountServiceClient = accountServiceClient;
    }

    /**
     * Submit a transaction event.
     */
    @PostMapping("/events")
    public ResponseEntity<?> submitEvent(@RequestBody EventRequest request) {
        logger.info("Received transaction event: {} for account: {}", request.eventId(), request.accountId());
        // 1. Validation
        String validationError = validateRequest(request);
        if (validationError != null) {
            return ResponseEntity.badRequest().body(new ErrorResponse("Validation Failed", validationError));
        }

        // 2. Idempotency Check: check if eventId already exists
        Optional<EventRecord> existingEvent = eventRepository.findById(request.eventId());
        if (existingEvent.isPresent()) {
            // "On a duplicate submission, return the original event with an appropriate status code."
            return ResponseEntity.ok(existingEvent.get());
        }

        // 3. Call Account Service & handle graceful degradation
        try {
            accountServiceClient.applyTransaction(request.accountId(), request);
        } catch (CallNotPermittedException e) {
            // Circuit Breaker is OPEN
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new ErrorResponse("Service Unavailable", "Account Service is unavailable (Circuit Breaker is OPEN)."));
        } catch (ResourceAccessException e) {
            // Account Service is unreachable (Timeout or Connection Refused)
            // "When the Account Service is unavailable: POST /events - Return an appropriate error (e.g., 503 Service Unavailable) rather than hanging or returning a 500."
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new ErrorResponse("Service Unavailable", "Account Service is currently unreachable. Please try again later."));
        } catch (HttpStatusCodeException e) {
            // Account Service returned an HTTP error code (e.g. 4xx/5xx)
            return ResponseEntity.status(e.getStatusCode())
                    .body(new ErrorResponse("Account Service Error", e.getResponseBodyAsString()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new ErrorResponse("Internal Error", "An error occurred while forwarding the transaction."));
        }

        // 4. Save event locally if Account Service processed it successfully
        EventRecord eventRecord = new EventRecord();
        eventRecord.setEventId(request.eventId());
        eventRecord.setAccountId(request.accountId());
        eventRecord.setType(request.type().toUpperCase());
        eventRecord.setAmount(request.amount());
        eventRecord.setCurrency(request.currency());
        eventRecord.setEventTimestamp(request.eventTimestamp());
        eventRecord.setMetadata(request.metadata());

        EventRecord savedRecord = eventRepository.save(eventRecord);
        return ResponseEntity.status(HttpStatus.CREATED).body(savedRecord);
    }

    /**
     * Retrieve a single event by its ID.
     * Works even if Account Service is offline.
     */
    @GetMapping("/events/{id}")
    public ResponseEntity<?> getEventById(@PathVariable String id) {
        Optional<EventRecord> eventRecord = eventRepository.findById(id);
        if (eventRecord.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(new ErrorResponse("Not Found", "Event with ID " + id + " does not exist."));
        }
        return ResponseEntity.ok(eventRecord.get());
    }

    /**
     * List events for an account, ordered by event timestamp.
     * Works even if Account Service is offline.
     */
    @GetMapping("/events")
    public ResponseEntity<?> getEventsForAccount(@RequestParam("account") String accountId) {
        List<EventRecord> events = eventRepository.findByAccountIdOrderByEventTimestampAsc(accountId);
        return ResponseEntity.ok(events);
    }

    /**
     * Health check endpoint.
     */
    @GetMapping("/health")
    public ResponseEntity<?> healthCheck() {
        return ResponseEntity.ok().body(new HealthStatus("UP", "Event Gateway API is fully operational"));
    }

    /**
     * Utility method to validate request payload.
     */
    private String validateRequest(EventRequest request) {
        if (request.eventId() == null || request.eventId().isBlank()) {
            return "eventId is required";
        }
        if (request.accountId() == null || request.accountId().isBlank()) {
            return "accountId is required";
        }
        if (request.type() == null || (!"CREDIT".equalsIgnoreCase(request.type()) && !"DEBIT".equalsIgnoreCase(request.type()))) {
            return "type must be either 'CREDIT' or 'DEBIT'";
        }
        if (request.amount() == null || request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            return "amount must be greater than 0";
        }
        if (request.currency() == null || request.currency().isBlank()) {
            return "currency is required";
        }
        if (request.eventTimestamp() == null) {
            return "eventTimestamp is required";
        }
        return null;
    }

    // Inner DTO classes for clean JSON errors/health
    public static record ErrorResponse(String error, String message) {}
    public static record HealthStatus(String status, String details) {}
}
