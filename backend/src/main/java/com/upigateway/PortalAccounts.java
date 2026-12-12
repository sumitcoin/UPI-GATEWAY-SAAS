package com.upigateway;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class PortalAccounts {
    private final JdbcClient jdbc;
    private final PasswordEncoder passwords;

    PortalAccounts(JdbcClient jdbc, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    @Bean
    ApplicationRunner bootstrapPortalAdmin(@Value("${gateway.admin.email}") String email,
                                           @Value("${gateway.admin.password}") String password) {
        return args -> {
            if (email.isBlank() && password.isBlank()) {
                return;
            }
            if (email.isBlank() || password.isBlank()) {
                throw new IllegalStateException("Both admin bootstrap variables are required");
            }
            var existing = find(email);
            if (existing.isEmpty()) {
                insert(email, password, "ADMIN", "ACTIVE");
            } else if (!existing.get().role().equals("ADMIN")) {
                throw new IllegalStateException("Bootstrap email belongs to a merchant");
            }
        };
    }

    void register(String email, String password) {
        insert(email, password, "MERCHANT", "PENDING");
    }

    private void insert(String email, String password, String role, String status) {
        if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password must have at least 12 characters and at most 72 UTF-8 bytes");
        }
        try {
            jdbc.sql("""
                INSERT INTO portal_accounts (id, email, password_hash, role, status, created_at)
                VALUES (:id, :email, :hash, :role, :status, :now)
                """).param("id", UUID.randomUUID().toString()).param("email", normalize(email))
                .param("hash", passwords.encode(password)).param("role", role).param("status", status)
                .param("now", OffsetDateTime.now()).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Account already exists", exception);
        }
    }

    Optional<Account> find(String email) {
        return jdbc.sql("SELECT id, email, password_hash, role, status FROM portal_accounts WHERE email = :email")
            .param("email", normalize(email))
            .query((row, index) -> new Account(UUID.fromString(row.getString("id")), row.getString("email"),
                row.getString("password_hash"), row.getString("role"), row.getString("status"))).optional();
    }

    List<Profile> pending() {
        return jdbc.sql("""
            SELECT id, email, role, status FROM portal_accounts WHERE role = 'MERCHANT' AND status = 'PENDING'
            ORDER BY created_at, id LIMIT 100
            """).query((row, index) -> new Profile(UUID.fromString(row.getString("id")), row.getString("email"),
                row.getString("role"), row.getString("status"))).list();
    }

    @Transactional
    public void review(UUID id, String decision, String actor) {
        String status = switch (decision) {
            case "approve" -> "ACTIVE";
            case "reject" -> "REJECTED";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown review decision");
        };
        int updated = jdbc.sql("""
            UPDATE portal_accounts SET status = :status WHERE id = :id AND role = 'MERCHANT' AND status = 'PENDING'
            """).param("id", id.toString()).param("status", status).update();
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No pending merchant account for this review");
        }
        jdbc.sql("""
            INSERT INTO portal_reviews (merchant_id, actor_email, decision, reviewed_at)
            VALUES (:id, :actor, :decision, :now)
            """).param("id", id.toString()).param("actor", actor).param("decision", decision)
            .param("now", OffsetDateTime.now()).update();
    }

    private String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    record Account(UUID id, String email, String passwordHash, String role, String status) {
        Profile profile() {
            return new Profile(id, email, role, status);
        }
    }

    record Profile(UUID id, String email, String role, String status) {}
}
