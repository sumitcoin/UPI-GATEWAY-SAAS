package com.upigateway;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@RestController
@RequestMapping("/api")
class GatewayController {
    private final SandboxOrders orders;
    private final String checkoutBase;
    private final String apiKey;
    private final String apiSecret;

    GatewayController(SandboxOrders orders, @Value("${gateway.checkout-base-url}") String checkoutBase,
                      @Value("${gateway.api-key}") String apiKey, @Value("${gateway.api-secret}") String apiSecret) {
        this.orders = orders;
        this.checkoutBase = checkoutBase.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.apiSecret = apiSecret;
    }

    @GetMapping("/health")
    Envelope<String> health() {
        return new Envelope<>(true, "up");
    }

    @PostMapping("/v1/orders")
    ResponseEntity<Envelope<OrderResponse>> create(
        @RequestHeader(value = "X-Api-Key", defaultValue = "") String key,
        @RequestHeader(value = "X-Api-Secret", defaultValue = "") String secret,
        @Valid @RequestBody CreateOrder request) {
        authenticate(key, secret);
        var order = orders.create(request.clientOrderId(), request.amount().setScale(2, RoundingMode.UNNECESSARY));
        return ResponseEntity.status(HttpStatus.CREATED).body(new Envelope<>(true, view(order)));
    }

    @GetMapping("/v1/orders/{reference}")
    Envelope<OrderResponse> lookup(
        @RequestHeader(value = "X-Api-Key", defaultValue = "") String key,
        @RequestHeader(value = "X-Api-Secret", defaultValue = "") String secret,
        @PathVariable String reference) {
        authenticate(key, secret);
        return new Envelope<>(true, view(orders.findByReference(reference)));
    }

    @GetMapping("/sandbox/pay/{id}")
    Envelope<OrderResponse> checkout(@PathVariable UUID id) {
        return new Envelope<>(true, view(orders.checkout(id)));
    }

    @PostMapping("/sandbox/pay/{id}/simulate")
    ResponseEntity<Envelope<OrderResponse>> simulate(@PathVariable UUID id, @Valid @RequestBody Simulation request) {
        var order = orders.simulate(id, request.outcome());
        if (request.outcome().equals("timeout")) {
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(new Envelope<>(false, view(order)));
        }
        return ResponseEntity.ok(new Envelope<>(true, view(order)));
    }

    private void authenticate(String key, String secret) {
        boolean keyMatches = matches(apiKey, key);
        boolean secretMatches = matches(apiSecret, secret);
        if (apiKey.isBlank() || apiSecret.isBlank() || !keyMatches || !secretMatches) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid sandbox API credentials");
        }
    }

    private boolean matches(String expected, String received) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), received.getBytes(StandardCharsets.UTF_8));
    }

    private OrderResponse view(SandboxOrders.Order order) {
        return OrderResponse.from(order, checkoutBase);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record OrderResponse(UUID orderId, String clientOrderId, String amount, String currency, String status,
                         String environment, boolean test, String paymentUrl, OffsetDateTime simulatedAt,
                         OffsetDateTime createdAt, OffsetDateTime expiresAt, OffsetDateTime paidAt) {
        static OrderResponse from(SandboxOrders.Order order, String checkoutBase) {
            return new OrderResponse(order.orderId(), order.clientOrderId(), order.amount().toPlainString(),
                "INR", order.status(), "sandbox", true, checkoutBase + "/sandbox/pay/" + order.orderId(),
                order.simulatedAt(), order.createdAt(), order.expiresAt(), order.paidAt());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record CreateOrder(@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String clientOrderId,
                       @NotNull @DecimalMin("1") @DecimalMax("100000") @Digits(integer = 6, fraction = 2)
                       BigDecimal amount) {}

    record Simulation(@NotNull String outcome) {}

    record Envelope<T>(boolean success, T data) {}

}
