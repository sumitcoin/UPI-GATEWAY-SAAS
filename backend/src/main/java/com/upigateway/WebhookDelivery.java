package com.upigateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "gateway.webhook.enabled", havingValue = "true")
class WebhookDelivery {
    private static final int MAX_ATTEMPTS = 8;
    private final JdbcClient jdbc;
    private final URI receiver;
    private final byte[] secret;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    WebhookDelivery(JdbcClient jdbc, @Value("${gateway.webhook.url}") URI receiver,
                    @Value("${gateway.webhook.secret}") String secret) {
        if (!"https".equalsIgnoreCase(receiver.getScheme()) || receiver.getHost() == null
            || receiver.getUserInfo() != null || receiver.getFragment() != null || secret.isBlank()) {
            throw new IllegalArgumentException("Webhook delivery requires a configured HTTPS receiver and signing secret");
        }
        this.jdbc = jdbc;
        this.receiver = receiver;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @Scheduled(fixedDelay = 5000)
    void deliverDue() {
        var candidates = jdbc.sql("""
            SELECT event_id, event_name, payload, attempts FROM gateway_webhook_outbox
            WHERE delivered_at IS NULL AND attempts < :max AND available_at <= :now
            ORDER BY available_at, event_id FETCH FIRST 20 ROWS ONLY
            """).param("max", MAX_ATTEMPTS).param("now", OffsetDateTime.now())
            .query((row, index) -> new Event(row.getObject(1, UUID.class), row.getString(2),
                row.getString(3), row.getInt(4))).list();
        for (var candidate : candidates) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            deliver(candidate);
        }
    }

    private void deliver(Event event) {
        var now = OffsetDateTime.now();
        var claim = UUID.randomUUID();
        int claimed = jdbc.sql("""
            UPDATE gateway_webhook_outbox SET claim_token = :claim, available_at = :lease
            WHERE event_id = :id AND delivered_at IS NULL AND available_at <= :now AND attempts = :attempts
            """).param("claim", claim).param("lease", now.plusSeconds(60)).param("id", event.id())
            .param("now", now).param("attempts", event.attempts()).update();
        if (claimed == 0) {
            return;
        }

        String error = post(event);
        var completed = OffsetDateTime.now();
        jdbc.sql("""
            UPDATE gateway_webhook_outbox SET delivered_at = :delivered, last_error = :error,
                attempts = attempts + 1, available_at = :retry, claim_token = NULL
            WHERE event_id = :id AND claim_token = :claim
            """).param("delivered", error == null ? completed : null, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
            .param("error", error, java.sql.Types.VARCHAR)
            .param("retry", completed.plusSeconds(15L << event.attempts()))
            .param("id", event.id()).param("claim", claim).update();
    }

    private String post(Event event) {
        long timestamp = Instant.now().getEpochSecond();
        var request = HttpRequest.newBuilder(receiver).timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .header("X-Signature", sign(secret, timestamp, event.payload()))
            .header("X-Signature-Timestamp", Long.toString(timestamp))
            .header("X-Webhook-Timestamp", Long.toString(timestamp))
            .header("X-Event", event.name()).header("X-Event-Id", event.id().toString())
            .POST(HttpRequest.BodyPublishers.ofString(event.payload())).build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return status >= 200 && status < 300 ? null : "HTTP_" + status;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return "INTERRUPTED";
        } catch (IOException exception) {
            return "TRANSPORT_ERROR";
        }
    }

    static String sign(byte[] secret, long timestamp, String payload) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            var hash = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
            return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hash);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not sign gateway webhook", exception);
        }
    }

    private record Event(UUID id, String name, String payload, int attempts) {}
}
