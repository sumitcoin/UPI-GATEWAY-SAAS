package com.upigateway;

import java.time.OffsetDateTime;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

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
        try {
            var payload = json.writeValueAsString(new Payload(id, event, order));
            jdbc.sql("""
                INSERT INTO gateway_webhook_outbox (event_id, order_id, event_name, payload, available_at)
                VALUES (:id, :order, :event, :payload, :available)
                """).param("id", id).param("order", order.orderId()).param("event", event)
                .param("payload", payload).param("available", OffsetDateTime.now()).update();
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize gateway webhook", exception);
        }
    }

    record Payload(@com.fasterxml.jackson.annotation.JsonProperty("event_id") UUID eventId,
                   String event, GatewayController.OrderResponse data) {}
}
