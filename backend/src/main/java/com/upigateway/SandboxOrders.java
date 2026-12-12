package com.upigateway;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class SandboxOrders {
    private final JdbcClient jdbc;
    private final WebhookOutbox outbox;
    private final String checkoutBase;

    SandboxOrders(JdbcClient jdbc, WebhookOutbox outbox, @Value("${gateway.checkout-base-url}") String checkoutBase) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.checkoutBase = checkoutBase.replaceAll("/+$", "");
    }

    Order create(String clientId, BigDecimal amount) {
        var id = UUID.randomUUID();
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        var expiry = now.plusMinutes(30);
        try {
            jdbc.sql("""
                INSERT INTO sandbox_orders (order_id, client_order_id, amount, status, created_at, expires_at)
                VALUES (:id, :client, :amount, 'pending', :now, :expiry)
                """).param("id", id.toString()).param("client", clientId).param("amount", amount)
                .param("now", now).param("expiry", expiry).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Client order ID already exists", exception);
        }
        return new Order(id, clientId, amount, "pending", now, expiry, null, null);
    }

    @Transactional
    public Order findByReference(String reference) {
        try {
            var id = UUID.fromString(reference);
            if (id.toString().equalsIgnoreCase(reference)) {
                var exact = query("order_id", id.toString());
                if (exact.isPresent()) {
                    return expireIfDue(exact.get());
                }
            }
        } catch (IllegalArgumentException ignored) {
            // A merchant reference need not be a UUID.
        }
        return expireIfDue(query("client_order_id", reference).orElseThrow(this::notFound));
    }

    @Transactional
    public Order checkout(UUID id) {
        return expireIfDue(load(id));
    }

    @Transactional
    public Order simulate(UUID id, String outcome) {
        var order = checkout(id);
        if (!order.status().equals("pending") || order.simulatedAt() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order can no longer be simulated");
        }
        var status = switch (outcome) {
            case "success" -> "paid";
            case "failed" -> "failed";
            case "invalid_reference" -> throw new ResponseStatusException(
                HttpStatus.UNPROCESSABLE_ENTITY, "The simulated transaction reference is invalid");
            case "expired" -> "expired";
            case "pending", "timeout" -> "pending";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown sandbox outcome");
        };
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        var updated = jdbc.sql("""
            UPDATE sandbox_orders SET status = :status, paid_at = :paid, simulated_at = :now
            WHERE order_id = :id AND status = 'pending' AND simulated_at IS NULL AND expires_at > :now
            """).param("id", id.toString()).param("status", status)
            .param("paid", status.equals("paid") ? now : null, java.sql.Types.TIMESTAMP)
            .param("now", now).update();
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order transitioned during simulation");
        }
        var result = load(id);
        var event = switch (outcome) {
            case "success" -> "order.paid";
            case "timeout" -> "order.timeout";
            default -> "order." + status;
        };
        outbox.record(event, GatewayController.OrderResponse.from(result, checkoutBase));
        return result;
    }

    private Order expireIfDue(Order order) {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        if (order.status().equals("pending") && !order.expiresAt().isAfter(now)) {
            jdbc.sql("""
                UPDATE sandbox_orders SET status = 'expired'
                WHERE order_id = :id AND status = 'pending' AND expires_at <= :now
                """).param("id", order.orderId().toString()).param("now", now).update();
            return load(order.orderId());
        }
        return order;
    }

    private Order load(UUID id) {
        return query("order_id", id.toString()).orElseThrow(this::notFound);
    }

    private java.util.Optional<Order> query(String column, String value) {
        return jdbc.sql("""
            SELECT order_id, client_order_id, amount, status, created_at, expires_at, paid_at, simulated_at
            FROM sandbox_orders WHERE
            """ + " " + column + " = :value").param("value", value)
            .query((row, index) -> new Order(
                UUID.fromString(row.getString("order_id")), row.getString("client_order_id"),
                row.getBigDecimal("amount"), row.getString("status"),
                row.getObject("created_at", OffsetDateTime.class),
                row.getObject("expires_at", OffsetDateTime.class),
                row.getObject("paid_at", OffsetDateTime.class), row.getObject("simulated_at", OffsetDateTime.class)))
            .optional();
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
    }

    record Order(UUID orderId, String clientOrderId, BigDecimal amount, String status,
                 OffsetDateTime createdAt, OffsetDateTime expiresAt, OffsetDateTime paidAt,
                 OffsetDateTime simulatedAt) {}
}
