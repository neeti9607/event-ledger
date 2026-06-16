# Event Ledger System

An event ledger system composed of two Spring Boot microservices that process financial transaction events. The system is designed to handle out-of-order event delivery, duplicate/idempotent requests, and behave gracefully under load or service degradation.

## Architecture Overview

```
                          ┌──────────────────────┐
Browser / Client ──────→  │  Event Gateway API    │
                          │  (public-facing:8080) │
                          └──────┬───────────────┘
                                 │ REST (sync)
                                 ▼
                          ┌──────────────────────┐
                          │  Account Service      │
                          │  (internal:8081)      │
                          └──────────────────────┘
```

1. **Event Gateway API (Port `8080`)**:
   - The public-facing entry point.
   - Responsible for event validation, storing incoming event records in its local H2 database, and forwarding transactions to the Account Service.
   - Enforces event-level idempotency and orders event lists chronologically by original `eventTimestamp`.
   - Incorporates a **Circuit Breaker** and **Retry with Exponential Backoff** when calling the Account Service.

2. **Account Service (Port `8081`)**:
   - The internal domain service.
   - Stores transaction records in its local H2 database.
   - Computes account balances dynamically (`sum(CREDIT) - sum(DEBIT)`) to prevent state drift from out-of-order events.
   - Enforces transaction-level idempotency to prevent double-posting.

---

## Design Choices & Resiliency Strategy

### Resilience4j Circuit Breaker & Retry
To satisfy the resiliency requirement, the **Event Gateway** calls the **Account Service** using an `AccountServiceClient` protected by Resilience4j annotations:
* **Circuit Breaker (`accountService`)**:
  - Automatically monitors call success/failure rates.
  - If the failure rate exceeds 50% over a sliding window of 10 calls, the circuit opens, preventing further downstream requests and immediately returning a `503 Service Unavailable` response to protect resources.
  - After `10s` in the `OPEN` state, it transitions to `HALF_OPEN` to probe the service with 3 test requests.
* **Retry with Exponential Backoff (`accountService`)**:
  - If a call fails due to a transient error (e.g., temporary network blip), it retries up to 3 times.
  - Backoff starts at `500ms` and doubles with each attempt (`exponentialBackoffMultiplier: 2`) to avoid spamming the downstream service as it recovers.

### Graceful Degradation
* If the `Account Service` is down, `POST /events` degrades gracefully, failing fast with a `503 Service Unavailable` code without hanging or blocking resource threads.
* `GET /events/{id}` and `GET /events?account=...` continue to serve request payloads successfully because the Gateway queries its own local database.

### Distributed Tracing & Observability
* **Trace Propagation**: Micrometer Tracing with OpenTelemetry automatically generates a Trace ID for every incoming request and propagates it downstream to the Account Service using standard W3C `traceparent` headers.
* **Structured Logging**: Standard JSON logging output formatted with `logback-spring.xml` includes `traceId`, `spanId`, `service`, `level`, and the log `message` for simplified log aggregation and correlation.

---

## Getting Started

### Prerequisites
- **Java 21** (JDK 21+)
- **Maven 3.8+**
- **Docker** and **Docker Compose** (optional)

### Method 1: Running with Docker Compose (Recommended)
This starts both services automatically.

1. Build and start the containers:
   ```bash
   docker-compose up --build
   ```
2. The services will be accessible at:
   - Event Gateway: `http://localhost:8080`
   - Account Service: `http://localhost:8081`

### Method 2: Running Locally (Manual)
1. Build the parent project:
   ```bash
   mvn clean package -DskipTests
   ```
2. Run the **Account Service**:
   ```bash
   java -jar account-service/target/account-service-1.0.0-SNAPSHOT.jar
   ```
3. Run the **Event Gateway**:
   ```bash
   java -jar event-gateway/target/event-gateway-1.0.0-SNAPSHOT.jar
   ```

---

## Running the Tests

To run the full suite of unit, integration, and resilience tests across all modules, run:
```bash
mvn test
```
This executes:
- **`AccountControllerTest`**: Validates balance computations, transaction-level idempotency, and account details.
- **`GatewayControllerTest`**: Validates validation rules, out-of-order chronological sorting, trace propagation mocking, and Circuit Breaker/service failure responses.

---

## API Documentation & Verification

### 1. Submit a Transaction Event
```bash
curl -X POST http://localhost:8080/events \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "evt-001",
    "accountId": "acct-123",
    "type": "CREDIT",
    "amount": 150.00,
    "currency": "USD",
    "eventTimestamp": "2026-05-15T14:02:11Z"
  }'
```

### 2. Retrieve a Specific Event
```bash
curl http://localhost:8080/events/evt-001
```

### 3. List Events for an Account (Ordered Chronologically)
```bash
curl "http://localhost:8080/events?account=acct-123"
```

### 4. Query Account Balance
```bash
curl http://localhost:8081/accounts/acct-123/balance
```

### 5. Query Account Details & Transactions
```bash
curl http://localhost:8081/accounts/acct-123
```
