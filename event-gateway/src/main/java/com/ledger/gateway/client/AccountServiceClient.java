package com.ledger.gateway.client;

import com.ledger.gateway.dto.EventRequest;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

@Service
public class AccountServiceClient {

    private final RestTemplate restTemplate;
    private final String accountServiceUrl;

    public AccountServiceClient(
            RestTemplateBuilder restTemplateBuilder,
            @Value("${account.service.url:http://localhost:8081}") String accountServiceUrl) {
        
        this.restTemplate = restTemplateBuilder
                .setConnectTimeout(Duration.ofSeconds(2))
                .setReadTimeout(Duration.ofSeconds(2))
                .build();
        this.accountServiceUrl = accountServiceUrl;
    }

    /**
     * Forwards the event transaction to the internal Account Service.
     * Protected by Resilience4j Circuit Breaker and Retry.
     */
    @CircuitBreaker(name = "accountService")
    @Retry(name = "accountService")
    public ResponseEntity<Void> applyTransaction(String accountId, EventRequest eventRequest) {
        String url = accountServiceUrl + "/accounts/" + accountId + "/transactions";
        
        HttpEntity<EventRequest> requestEntity = new HttpEntity<>(eventRequest);
        
        // Synchronous call to internal service
        return restTemplate.postForEntity(url, requestEntity, Void.class);
    }
}
