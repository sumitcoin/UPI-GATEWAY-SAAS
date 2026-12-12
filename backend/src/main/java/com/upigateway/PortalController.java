package com.upigateway;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/portal")
class PortalController {
    private final PortalAccounts accounts;

    PortalController(PortalAccounts accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/csrf")
    CsrfDetails csrf(CsrfToken token) {
        return new CsrfDetails(token.getHeaderName(), token.getToken());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void register(@Valid @RequestBody Registration registration) {
        accounts.register(registration.email(), registration.password());
    }

    @GetMapping("/me")
    PortalAccounts.Profile me(Principal principal) {
        return accounts.find(principal.getName()).map(PortalAccounts.Account::profile)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }

    @GetMapping("/admin/merchants")
    List<PortalAccounts.Profile> pending() {
        return accounts.pending();
    }

    @PostMapping("/admin/merchants/{id}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@PathVariable UUID id, @Valid @RequestBody Review review, Principal principal) {
        accounts.review(id, review.decision(), principal.getName());
    }

    record CsrfDetails(String headerName, String token) {}

    record Registration(@Email @NotBlank @Size(max = 254) String email,
                        @NotBlank @Size(min = 12, max = 72) String password) {}

    record Review(@NotBlank String decision) {}
}
