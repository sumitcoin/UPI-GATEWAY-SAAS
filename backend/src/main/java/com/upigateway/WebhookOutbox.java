package com.upigateway;

import java.time.OffsetDateTime;
import java.math.BigDecimal;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class WebhookOutbox {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    WebhookOutbox(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    void record(String event, GatewayController.OrderResponse order) {
        var id = UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO gateway_webhook_outbox (event_id, order_id, event_name, payload, available_at)
            VALUES (:id, :order, :event, :payload, :available)
            """).param("id", id.toString()).param("order", order.orderId().toString()).param("event", event)
            .param("payload", serialize(new Payload(id, event, order))).param("available", OffsetDateTime.now()).update();
    }

    void recordLivePaid(LiveOrders.Order order, OffsetDateTime paidAt) {
        var id = UUID.randomUUID();
        var data = new LivePayment(order.id(), order.clientReference(),
            BigDecimal.valueOf(order.amountMinor(), 2).toPlainString(), "INR", "paid", "live", false, order.utr(), paidAt);
        jdbc.sql("""
            INSERT INTO gateway_webhook_outbox (event_id, live_order_id, merchant_id, event_name, payload, available_at)
            SELECT :id, id, merchant_id, 'order.paid', :payload, :available FROM live_orders WHERE id = :order
            """).param("id", id.toString()).param("order", order.id().toString()).param("available", paidAt)
            .param("payload", serialize(new Payload(id, "order.paid", data))).update();
    }

    private String serialize(Payload payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize gateway webhook", exception);
        }
    }

    record Payload(@JsonProperty("event_id") UUID eventId, String event, Object data) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record LivePayment(UUID orderId, String clientOrderId, String amount, String currency, String status,
                       String environment, boolean test, String utr, OffsetDateTime paidAt) {}
}
