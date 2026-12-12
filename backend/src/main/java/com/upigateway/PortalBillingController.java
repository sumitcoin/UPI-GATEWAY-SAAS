package com.upigateway;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/portal")
class PortalBillingController {
    private final PortalBilling billing;
    private final PortalAccounts accounts;
    private final String instructions;

    PortalBillingController(PortalBilling billing, PortalAccounts accounts,
                            @Value("${gateway.billing.instructions}") String instructions) {
        this.billing = billing;
        this.accounts = accounts;
        this.instructions = instructions;
    }

    @GetMapping("/billing")
    BillingView billing(Principal principal) {
        return new BillingView(billing.plans(), billing.invoices(accountId(principal)), instructions);
    }

    @PostMapping("/billing/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    PortalBilling.Invoice issue(@Valid @RequestBody Issue request, Principal principal) {
        if (instructions.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Billing payment instructions are not configured");
        }
        return billing.issue(accountId(principal), request.planId());
    }

    @PostMapping("/billing/invoices/{id}/reference")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void submit(@PathVariable UUID id, @Valid @RequestBody Reference request, Principal principal) {
        billing.submit(accountId(principal), id, request.reference());
    }

    @PostMapping("/billing/invoices/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable UUID id, Principal principal) {
        billing.cancel(accountId(principal), id);
    }

    @GetMapping("/admin/billing/reviews")
    List<PortalBilling.ReviewInvoice> reviews() {
        return billing.reviews();
    }

    @PostMapping("/admin/billing/plans")
    @ResponseStatus(HttpStatus.CREATED)
    PortalBilling.Plan createPlan(@Valid @RequestBody Plan request) {
        return billing.createPlan(request.name(), request.interval(), request.amountMinor());
    }

    @PostMapping("/admin/billing/reviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@PathVariable UUID id, @Valid @RequestBody Review request, Principal principal) {
        billing.review(id, accountId(principal), request.decision(), request.confirmedAmountMinor(), request.evidence());
    }

    private UUID accountId(Principal principal) {
        return accounts.find(principal.getName()).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED)).id();
    }

    record BillingView(List<PortalBilling.Plan> plans, List<PortalBilling.Invoice> invoices, String instructions) {}
    record Issue(@NotNull UUID planId) {}
    record Reference(@NotNull @Pattern(regexp = "[A-Za-z0-9-]{6,80}") String reference) {}
    record Plan(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "monthly|yearly") String interval,
                @NotNull @Min(1) @Max(1000000000) Long amountMinor) {}
    record Review(@NotNull @Pattern(regexp = "approve|reject") String decision, @Min(1) Long confirmedAmountMinor,
                  @NotBlank @Size(max = 500) String evidence) {}
}
