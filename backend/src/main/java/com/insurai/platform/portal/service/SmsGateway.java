package com.insurai.platform.portal.service;

import java.time.Duration;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SmsGateway {

    private static final Logger log = LoggerFactory.getLogger(SmsGateway.class);

    private final String gatewayUrl;
    private final String gatewayToken;
    private final RestClient restClient;

    public SmsGateway(
            @Value("${platform.sms.gateway-url:}") String gatewayUrl,
            @Value("${platform.sms.gateway-token:}") String gatewayToken) {
        this.gatewayUrl = gatewayUrl;
        this.gatewayToken = gatewayToken;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    public void requireConfigured() {
        if (gatewayUrl.isBlank() || gatewayToken.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Mobile verification is not configured. Contact your administrator.");
        }
    }

    public void send(String phoneNumber, String message) {
        requireConfigured();

        try {
            restClient.post()
                    .uri(gatewayUrl)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + gatewayToken)
                    .body(Map.of("to", phoneNumber, "message", message))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException exception) {
            log.warn("SMS gateway request failed ({})", exception.getClass().getSimpleName());
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not send the verification code. Please try again later.");
        }
    }
}
