package com.ledger.gateway.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public record EventRequest(
    String eventId,
    String accountId,
    String type,
    BigDecimal amount,
    String currency,
    Instant eventTimestamp,
    Map<String, Object> metadata
) {}
