package com.ledger.account.dto;

import com.ledger.account.domain.Transaction;
import java.math.BigDecimal;
import java.util.List;

public record AccountResponse(
    String accountId,
    BigDecimal balance,
    String currency,
    List<Transaction> transactions
) {}
