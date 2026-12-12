package com.upigateway;

import java.time.OffsetDateTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class PortalBilling {
    private final JdbcClient db;

    PortalBilling(JdbcClient db) {
        this.db = db;
    }

    List<Plan> plans() {
        return db.sql("SELECT id, name, billing_interval, amount_minor FROM portal_plans ORDER BY name, id")
            .query((row, index) -> mapPlan(row)).list();
    }

    Plan createPlan(String name, String interval, long amountMinor) {
        var plan = new Plan(UUID.randomUUID(), name.strip(), interval, amountMinor);
        db.sql("INSERT INTO portal_plans (id, name, billing_interval, amount_minor) VALUES (:id, :name, :interval, :amount)")
            .param("id", plan.id().toString()).param("name", plan.name()).param("interval", interval)
            .param("amount", amountMinor).update();
        return plan;
    }

    List<Invoice> invoices(UUID merchant) {
        return db.sql("""
            SELECT id, plan_name, billing_interval, amount_minor, status, payment_reference, issued_at, paid_at, access_until
            FROM portal_invoices WHERE merchant_id = :owner ORDER BY issued_at DESC, id LIMIT 100
            """).param("owner", merchant.toString()).query((row, index) -> new Invoice(
                UUID.fromString(row.getString("id")), row.getString("plan_name"), row.getString("billing_interval"),
                row.getLong("amount_minor"), row.getString("status"), row.getString("payment_reference"),
                row.getObject("issued_at", OffsetDateTime.class), row.getObject("paid_at", OffsetDateTime.class),
                row.getObject("access_until", OffsetDateTime.class))).list();
    }

    List<ReviewInvoice> reviews() {
        return db.sql("""
            SELECT i.id, a.email, i.plan_name, i.amount_minor, i.payment_reference, i.issued_at
            FROM portal_invoices i JOIN portal_accounts a ON a.id = i.merchant_id
            WHERE i.status = 'REVIEW' ORDER BY i.issued_at, i.id LIMIT 100
            """).query((row, index) -> new ReviewInvoice(UUID.fromString(row.getString("id")),
                row.getString("email"), row.getString("plan_name"), row.getLong("amount_minor"),
                row.getString("payment_reference"), row.getObject("issued_at", OffsetDateTime.class))).list();
    }

    Invoice issue(UUID merchant, UUID planId) {
        var plan = db.sql("SELECT id, name, billing_interval, amount_minor FROM portal_plans WHERE id = :id")
            .param("id", planId.toString()).query((row, index) -> mapPlan(row)).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found"));
        var id = UUID.randomUUID();
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        try {
            db.sql("""
                INSERT INTO portal_invoices (id, merchant_id, open_slot, plan_id, plan_name, billing_interval,
                    amount_minor, status, issued_at)
                VALUES (:id, :owner, :owner, :plan, :name, :interval, :amount, 'ISSUED', :now)
                """).param("id", id.toString()).param("owner", merchant.toString()).param("plan", plan.id().toString())
                .param("name", plan.name()).param("interval", plan.billingInterval())
                .param("amount", plan.amountMinor()).param("now", now).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Finish the open invoice before requesting another", exception);
        }
        return new Invoice(id, plan.name(), plan.billingInterval(), plan.amountMinor(), "ISSUED", null, now, null, null);
    }

    void submit(UUID merchant, UUID invoiceId, String reference) {
        try {
            int updated = db.sql("""
                UPDATE portal_invoices SET status = 'REVIEW', payment_reference = :reference
                WHERE id = :id AND merchant_id = :owner AND status = 'ISSUED'
                """).param("id", invoiceId.toString()).param("owner", merchant.toString())
                .param("reference", reference.toUpperCase(Locale.ROOT)).update();
            if (updated != 1) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Open invoice not found");
            }
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment reference is already in use", exception);
        }
    }

    void cancel(UUID merchant, UUID invoiceId) {
        int updated = db.sql("""
            UPDATE portal_invoices SET status = 'CANCELLED', open_slot = NULL
            WHERE id = :id AND merchant_id = :owner AND status = 'ISSUED'
            """).param("id", invoiceId.toString()).param("owner", merchant.toString()).update();
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Open invoice not found");
        }
    }

    @Transactional
    public void review(UUID invoiceId, UUID admin, String decision, Long confirmedAmountMinor, String evidence) {
        var locked = db.sql("""
            SELECT merchant_id, payment_reference, amount_minor, billing_interval FROM portal_invoices
            WHERE id = :id AND status = 'REVIEW' FOR UPDATE
            """).param("id", invoiceId.toString()).query((row, index) -> new Pending(
                UUID.fromString(row.getString("merchant_id")), row.getString("payment_reference"),
                row.getLong("amount_minor"), row.getString("billing_interval"))).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Invoice is not awaiting review"));
        var now = OffsetDateTime.now(ZoneOffset.UTC);

        if (decision.equals("approve")) {
            if (confirmedAmountMinor == null || confirmedAmountMinor != locked.amountMinor()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Verified amount must equal the invoice amount");
            }
            var previous = db.sql("SELECT MAX(access_until) FROM portal_invoices WHERE merchant_id = :owner AND status = 'PAID'")
                .param("owner", locked.merchantId().toString()).query((row, index) -> row.getObject(1, OffsetDateTime.class))
                .optional().orElse(now);
            var start = previous.isAfter(now) ? previous : now;
            var end = locked.billingInterval().equals("yearly") ? start.plusYears(1) : start.plusMonths(1);
            db.sql("""
                UPDATE portal_invoices SET status = 'PAID', open_slot = NULL, paid_at = :now, access_until = :end
                WHERE id = :id
                """).param("id", invoiceId.toString()).param("now", now).param("end", end).update();
        } else {
            db.sql("UPDATE portal_invoices SET status = 'ISSUED', payment_reference = NULL WHERE id = :id")
                .param("id", invoiceId.toString()).update();
        }
        db.sql("""
            INSERT INTO portal_invoice_reviews (id, invoice_id, admin_id, payment_reference, decision, evidence,
                verified_amount_minor, reviewed_at)
            VALUES (:id, :invoice, :admin, :reference, :decision, :evidence, :amount, :now)
            """).param("id", UUID.randomUUID().toString()).param("invoice", invoiceId.toString()).param("admin", admin.toString())
            .param("reference", locked.paymentReference()).param("decision", decision).param("evidence", evidence.strip())
            .param("amount", confirmedAmountMinor, java.sql.Types.BIGINT).param("now", now).update();
    }

    private Plan mapPlan(ResultSet row) throws SQLException {
        return new Plan(UUID.fromString(row.getString("id")), row.getString("name"),
            row.getString("billing_interval"), row.getLong("amount_minor"));
    }

    record Plan(UUID id, String name, String billingInterval, long amountMinor) {}

    record Invoice(UUID id, String planName, String billingInterval, long amountMinor, String status,
                   String paymentReference, OffsetDateTime issuedAt, OffsetDateTime paidAt, OffsetDateTime accessUntil) {}

    record ReviewInvoice(UUID id, String email, String planName, long amountMinor, String paymentReference,
                         OffsetDateTime issuedAt) {}

    private record Pending(UUID merchantId, String paymentReference, long amountMinor, String billingInterval) {}
}
