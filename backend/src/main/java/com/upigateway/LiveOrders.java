package com.upigateway;

import java.time.OffsetDateTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class LiveOrders {
    private final JdbcClient db;
    private final WebhookOutbox outbox;

    LiveOrders(JdbcClient db, WebhookOutbox outbox) {
        this.db = db;
        this.outbox = outbox;
    }

    List<Account> accounts(UUID merchant) {
        return db.sql("SELECT id, payee_name, vpa FROM live_payment_accounts WHERE merchant_id = :owner ORDER BY payee_name, id")
            .param("owner", merchant.toString()).query((row, index) -> mapAccount(row)).list();
    }

    Account addAccount(UUID merchant, String name, String vpa) {
        var account = new Account(UUID.randomUUID(), name.strip(), vpa);
        try {
            db.sql("""
                INSERT INTO live_payment_accounts (id, merchant_id, payee_name, vpa)
                VALUES (:id, :owner, :name, :vpa)
                """).param("id", account.id().toString()).param("owner", merchant.toString()).param("name", account.payeeName())
                .param("vpa", account.vpa()).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment account already exists", exception);
        }
        return account;
    }

    Order create(UUID merchant, UUID accountId, String reference, long amountMinor) {
        var account = db.sql("""
            SELECT id, payee_name, vpa FROM live_payment_accounts WHERE id = :id AND merchant_id = :owner
            """).param("id", accountId.toString()).param("owner", merchant.toString())
            .query((row, index) -> mapAccount(row)).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment account not found"));
        var id = UUID.randomUUID();
        var expiry = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(30);
        try {
            db.sql("""
                INSERT INTO live_orders (id, merchant_id, account_id, client_reference, payee_name, vpa, amount_minor, expires_at, status)
                VALUES (:id, :owner, :account, :reference, :name, :vpa, :amount, :expiry, 'PENDING')
                """).param("id", id.toString()).param("owner", merchant.toString()).param("account", account.id().toString())
                .param("reference", reference).param("name", account.payeeName()).param("vpa", account.vpa())
                .param("amount", amountMinor).param("expiry", expiry).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Client reference already exists", exception);
        }
        return checkout(id);
    }

    List<Order> orders(UUID merchant) {
        return db.sql("""
            SELECT id, client_reference, payee_name, vpa, amount_minor, expires_at, status, utr, paid_at
            FROM live_orders WHERE merchant_id = :owner ORDER BY expires_at DESC, id LIMIT 100
            """).param("owner", merchant.toString()).query((row, index) -> mapOrder(row)).list();
    }

    Order checkout(UUID id) {
        return db.sql("""
            SELECT id, client_reference, payee_name, vpa, amount_minor, expires_at, status, utr, paid_at
            FROM live_orders WHERE id = :id
            """).param("id", id.toString()).query((row, index) -> mapOrder(row)).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Checkout not found"));
    }

    void submit(UUID id, String utr) {
        try {
            int updated = db.sql("""
                UPDATE live_orders SET status = 'REVIEW', utr = :utr
                WHERE id = :id AND status = 'PENDING' AND expires_at > :now
                """).param("id", id.toString()).param("utr", utr).param("now", OffsetDateTime.now(ZoneOffset.UTC)).update();
            if (updated != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Checkout is unavailable for reference submission");
            }
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Reference cannot be accepted", exception);
        }
    }

    List<PendingReview> pending() {
        return db.sql("""
            SELECT o.id, a.email, o.client_reference, o.vpa, o.amount_minor, o.utr
            FROM live_orders o JOIN portal_accounts a ON a.id = o.merchant_id
            WHERE o.status = 'REVIEW' ORDER BY o.expires_at, o.id LIMIT 100
            """).query((row, index) -> new PendingReview(UUID.fromString(row.getString("id")),
                row.getString("email"), row.getString("client_reference"), row.getString("vpa"),
                row.getLong("amount_minor"), row.getString("utr"))).list();
    }

    @Transactional
    public void review(UUID id, UUID admin, String expectedUtr, String decision, Long amountMinor, String evidence) {
        var order = db.sql("""
            SELECT id, client_reference, payee_name, vpa, amount_minor, expires_at, status, utr, paid_at
            FROM live_orders WHERE id = :id AND status = 'REVIEW' AND utr = :utr FOR UPDATE
            """).param("id", id.toString()).param("utr", expectedUtr).query((row, index) -> mapOrder(row)).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Payment reference is no longer awaiting review"));
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        if (decision.equals("approve")) {
            if (amountMinor == null || amountMinor != order.amountMinor()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Verified amount must equal the payment amount");
            }
            db.sql("UPDATE live_orders SET status = 'PAID', paid_at = :now WHERE id = :id")
                .param("id", id.toString()).param("now", now).update();
            outbox.recordLivePaid(order, now);
        } else {
            db.sql("UPDATE live_orders SET status = 'PENDING', utr = NULL WHERE id = :id").param("id", id.toString()).update();
        }
        db.sql("""
            INSERT INTO live_order_reviews (id, order_id, admin_id, utr, decision, evidence, verified_amount_minor, reviewed_at)
            VALUES (:id, :order, :admin, :utr, :decision, :evidence, :amount, :now)
            """).param("id", UUID.randomUUID().toString()).param("order", id.toString()).param("admin", admin.toString())
            .param("utr", order.utr()).param("decision", decision).param("evidence", evidence.strip())
            .param("amount", amountMinor, java.sql.Types.BIGINT).param("now", now).update();
    }

    private Account mapAccount(ResultSet row) throws SQLException {
        return new Account(UUID.fromString(row.getString("id")), row.getString("payee_name"), row.getString("vpa"));
    }

    private Order mapOrder(ResultSet row) throws SQLException {
        return new Order(UUID.fromString(row.getString("id")), row.getString("client_reference"),
            row.getString("payee_name"), row.getString("vpa"), row.getLong("amount_minor"),
            row.getObject("expires_at", OffsetDateTime.class), row.getString("status"), row.getString("utr"),
            row.getObject("paid_at", OffsetDateTime.class));
    }

    record Account(UUID id, String payeeName, String vpa) {}

    record Order(UUID id, String clientReference, String payeeName, String vpa, long amountMinor,
                 OffsetDateTime expiresAt, String status, String utr, OffsetDateTime paidAt) {
        String currentStatus() {
            return status.equals("PENDING") && !expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC)) ? "EXPIRED" : status;
        }
    }

    record PendingReview(UUID id, String email, String clientReference, String vpa, long amountMinor, String utr) {}
}
