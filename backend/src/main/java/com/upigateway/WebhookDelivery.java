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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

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
    private final Receiver sandbox;
    private final Map<UUID, Receiver> merchants;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    WebhookDelivery(JdbcClient jdbc, ObjectMapper mapper, @Value("${gateway.webhook.url}") URI receiver,
                    @Value("${gateway.webhook.secret}") String secret,
                    @Value("${gateway.webhook.merchants}") String merchantConfig) {
        this.jdbc = jdbc;
        this.sandbox = receiver.toString().isBlank() && secret.isBlank() ? null : Receiver.of(receiver, secret);
        this.merchants = parseMerchants(mapper, merchantConfig);
        if (sandbox == null && merchants.isEmpty()) {
            throw new IllegalArgumentException("Webhook delivery requires at least one configured receiver");
        }
    }

    @Scheduled(fixedDelay = 5000)
    void deliverDue() {
        var ids = merchants.isEmpty() ? List.of("00000000-0000-0000-0000-000000000000")
            : merchants.keySet().stream().map(UUID::toString).toList();
        var candidates = jdbc.sql("""
            SELECT event_id, event_name, payload, attempts, merchant_id FROM gateway_webhook_outbox
            WHERE delivered_at IS NULL AND attempts < :max AND available_at <= :now
                AND ((:sandbox AND merchant_id IS NULL) OR merchant_id IN (:merchants))
            ORDER BY available_at, event_id LIMIT 20
            """).param("max", MAX_ATTEMPTS).param("now", OffsetDateTime.now()).param("sandbox", sandbox != null)
            .param("merchants", ids)
            .query((row, index) -> new Event(UUID.fromString(row.getString(1)), row.getString(2),
                row.getString(3), row.getInt(4), row.getString(5))).list();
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
            """).param("claim", claim.toString()).param("lease", now.plusSeconds(60)).param("id", event.id().toString())
            .param("now", now).param("attempts", event.attempts()).update();
        if (claimed == 0) {
            return;
        }

        var receiver = event.merchantId() == null ? sandbox : merchants.get(UUID.fromString(event.merchantId()));
        String error = post(event, receiver);
        var completed = OffsetDateTime.now();
        jdbc.sql("""
            UPDATE gateway_webhook_outbox SET delivered_at = :delivered, last_error = :error,
                attempts = attempts + 1, available_at = :retry, claim_token = NULL
            WHERE event_id = :id AND claim_token = :claim
            """).param("delivered", error == null ? completed : null, java.sql.Types.TIMESTAMP)
            .param("error", error, java.sql.Types.VARCHAR)
            .param("retry", completed.plusSeconds(15L << event.attempts()))
            .param("id", event.id().toString()).param("claim", claim.toString()).update();
    }

    private String post(Event event, Receiver receiver) {
        long timestamp = Instant.now().getEpochSecond();
        var request = HttpRequest.newBuilder(receiver.url()).timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .header("X-Signature", sign(receiver.secret(), timestamp, event.payload()))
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

    private static Map<UUID, Receiver> parseMerchants(ObjectMapper mapper, String config) {
        try {
            Map<UUID, ReceiverConfig> parsed = mapper.readValue(config, new TypeReference<>() {});
            return parsed.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                entry -> Receiver.of(entry.getValue().url(), entry.getValue().secret())));
        } catch (JsonProcessingException | NullPointerException exception) {
            throw new IllegalArgumentException("Invalid merchant webhook receiver configuration");
        }
    }

    private record ReceiverConfig(URI url, String secret) {}

    private record Receiver(URI url, byte[] secret) {
        private static Receiver of(URI url, String secret) {
            if (url == null || !"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null
                || url.getUserInfo() != null || url.getFragment() != null || secret == null || secret.isBlank()) {
                throw new IllegalArgumentException("Webhook delivery requires a configured HTTPS receiver and signing secret");
            }
            return new Receiver(url, secret.getBytes(StandardCharsets.UTF_8));
        }
    }

    private record Event(UUID id, String name, String payload, int attempts, String merchantId) {}
}
