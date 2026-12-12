package com.upigateway;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "gateway.live.enabled", havingValue = "true")
class LiveOrderController {
    private final LiveOrders orders;
    private final PortalAccounts accounts;
    private final String checkoutBase;

    LiveOrderController(LiveOrders orders, PortalAccounts accounts,
                        @Value("${gateway.checkout-base-url}") String checkoutBase) {
        this.orders = orders;
        this.accounts = accounts;
        this.checkoutBase = checkoutBase.replaceAll("/+$", "");
    }

    @GetMapping("/portal/live")
    MerchantView merchant(Principal principal) {
        var owner = ownerId(principal);
        return new MerchantView(orders.accounts(owner), orders.orders(owner).stream()
            .map(order -> new MerchantOrder(order.id(), order.clientReference(), order.amountMinor(), order.currentStatus(),
                checkoutBase + "/pay/" + order.id())).toList());
    }

    @PostMapping("/portal/live/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    LiveOrders.Account account(@Valid @RequestBody AddAccount request, Principal principal) {
        return orders.addAccount(ownerId(principal), request.payeeName(), request.vpa());
    }

    @PostMapping("/portal/live/orders")
    @ResponseStatus(HttpStatus.CREATED)
    MerchantOrder order(@Valid @RequestBody Create request, Principal principal) {
        var order = orders.create(ownerId(principal), request.accountId(), request.clientReference(), request.amountMinor());
        return new MerchantOrder(order.id(), order.clientReference(), order.amountMinor(), order.currentStatus(),
            checkoutBase + "/pay/" + order.id());
    }

    @GetMapping("/live/pay/{id}")
    Checkout checkout(@PathVariable UUID id) {
        var order = orders.checkout(id);
        var status = order.currentStatus();
        String intent = null;
        if (status.equals("PENDING")) {
            intent = UriComponentsBuilder.fromUriString("upi://pay")
                .queryParam("pa", "{vpa}").queryParam("pn", "{name}").queryParam("tr", "{id}")
                .queryParam("am", "{amount}").queryParam("cu", "INR").encode()
                .buildAndExpand(Map.of("vpa", order.vpa(), "name", order.payeeName(), "id", order.id(),
                    "amount", BigDecimal.valueOf(order.amountMinor(), 2).toPlainString())).toUriString();
        }
        return new Checkout(order.payeeName(), order.amountMinor(), status, intent, order.expiresAt());
    }

    @PostMapping("/live/pay/{id}/utr")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void submit(@PathVariable UUID id, @Valid @RequestBody Reference request) {
        orders.submit(id, request.utr());
    }

    @GetMapping("/portal/admin/live/reviews")
    List<LiveOrders.PendingReview> reviews() {
        return orders.pending();
    }

    @PostMapping("/portal/admin/live/reviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@PathVariable UUID id, @Valid @RequestBody Review request, Principal principal) {
        orders.review(id, ownerId(principal), request.utr(), request.decision(), request.verifiedAmountMinor(), request.evidence());
    }

    private UUID ownerId(Principal principal) {
        return accounts.find(principal.getName()).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED)).id();
    }

    record AddAccount(@NotBlank @Size(max = 80) String payeeName,
                      @NotNull @Pattern(regexp = "[a-zA-Z0-9._-]{2,80}@[a-zA-Z0-9.-]{2,30}") String vpa) {}

    record Create(@NotNull UUID accountId, @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String clientReference,
                  @NotNull @Min(100) @Max(10000000) Long amountMinor) {}

    record Reference(@NotNull @Pattern(regexp = "[0-9]{12}") String utr) {}

    record Review(@NotNull @Pattern(regexp = "[0-9]{12}") String utr,
                  @NotNull @Pattern(regexp = "approve|reject") String decision,
                  @Min(1) Long verifiedAmountMinor, @NotBlank @Size(max = 500) String evidence) {}

    record MerchantOrder(UUID id, String clientReference, long amountMinor, String status, String checkoutUrl) {}
    record MerchantView(List<LiveOrders.Account> accounts, List<MerchantOrder> orders) {}
    record Checkout(String payeeName, long amountMinor, String status, String upiIntent, OffsetDateTime expiresAt) {}
}
