package com.upigateway;

import java.time.OffsetDateTime;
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
            .param("owner", merchant).query(Account.class).list();
    }

    Account addAccount(UUID merchant, String name, String vpa) {
        var account = new Account(UUID.randomUUID(), name.strip(), vpa);
        try {
            db.sql("""
                INSERT INTO live_payment_accounts (id, merchant_id, payee_name, vpa)
                VALUES (:id, :owner, :name, :vpa)
                """).param("id", account.id()).param("owner", merchant).param("name", account.payeeName())
                .param("vpa", account.vpa()).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment account already exists", exception);
        }
        return account;
    }

    Order create(UUID merchant, UUID accountId, String reference, long amountMinor) {
        var account = db.sql("""
            SELECT id, payee_name, vpa FROM live_payment_accounts WHERE id = :id AND merchant_id = :owner
            """).param("id", accountId).param("owner", merchant).query(Account.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment account not found"));
        var id = UUID.randomUUID();
        var expiry = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(30);
        try {
            db.sql("""
                INSERT INTO live_orders (id, merchant_id, account_id, client_reference, payee_name, vpa, amount_minor, expires_at, status)
                VALUES (:id, :owner, :account, :reference, :name, :vpa, :amount, :expiry, 'PENDING')
                """).param("id", id).param("owner", merchant).param("account", account.id())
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
            FROM live_orders WHERE merchant_id = :owner ORDER BY expires_at DESC, id FETCH FIRST 100 ROWS ONLY
            """).param("owner", merchant).query(Order.class).list();
    }

    Order checkout(UUID id) {
        return db.sql("""
            SELECT id, client_reference, payee_name, vpa, amount_minor, expires_at, status, utr, paid_at
            FROM live_orders WHERE id = :id
            """).param("id", id).query(Order.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Checkout not found"));
    }

    void submit(UUID id, String utr) {
        try {
            int updated = db.sql("""
                UPDATE live_orders SET status = 'REVIEW', utr = :utr
                WHERE id = :id AND status = 'PENDING' AND expires_at > :now
                """).param("id", id).param("utr", utr).param("now", OffsetDateTime.now(ZoneOffset.UTC)).update();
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
            WHERE o.status = 'REVIEW' ORDER BY o.expires_at, o.id FETCH FIRST 100 ROWS ONLY
            """).query(PendingReview.class).list();
    }

    @Transactional
    public void review(UUID id, UUID admin, String expectedUtr, String decision, Long amountMinor, String evidence) {
        var order = db.sql("""
            SELECT id, client_reference, payee_name, vpa, amount_minor, expires_at, status, utr, paid_at
            FROM live_orders WHERE id = :id AND status = 'REVIEW' AND utr = :utr FOR UPDATE
            """).param("id", id).param("utr", expectedUtr).query(Order.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Payment reference is no longer awaiting review"));
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        if (decision.equals("approve")) {
            if (amountMinor == null || amountMinor != order.amountMinor()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Verified amount must equal the payment amount");
            }
            db.sql("UPDATE live_orders SET status = 'PAID', paid_at = :now WHERE id = :id")
                .param("id", id).param("now", now).update();
            outbox.recordLivePaid(order, now);
        } else {
            db.sql("UPDATE live_orders SET status = 'PENDING', utr = NULL WHERE id = :id").param("id", id).update();
        }
        db.sql("""
            INSERT INTO live_order_reviews (id, order_id, admin_id, utr, decision, evidence, verified_amount_minor, reviewed_at)
            VALUES (:id, :order, :admin, :utr, :decision, :evidence, :amount, :now)
            """).param("id", UUID.randomUUID()).param("order", id).param("admin", admin)
            .param("utr", order.utr()).param("decision", decision).param("evidence", evidence.strip())
            .param("amount", amountMinor, java.sql.Types.BIGINT).param("now", now).update();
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
