package com.upigateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.startsWith;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:portal-test",
    "gateway.admin.email=admin@example.com",
    "gateway.admin.password=Test-admin-credential",
    "gateway.billing.instructions=Staging payment instructions",
    "gateway.live.enabled=true"
})
@AutoConfigureMockMvc
class PortalAccessTest {
    private static final String PORTAL = "/api/portal";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void merchantRequiresApprovalAndCannotUseAdminEndpoints() throws Exception {
        mvc.perform(get(PORTAL + "/me")).andExpect(status().isUnauthorized());
        mvc.perform(post(PORTAL + "/register").contentType("application/json"))
            .andExpect(status().isForbidden());

        var merchant = new MockHttpSession();
        mvc.perform(withCsrf(post(PORTAL + "/register"), merchant).contentType("application/json")
                .content("""
                    {"email":"seller@example.com","password":"Test-merchant-credential"}
                    """))
            .andExpect(status().isAccepted());
        mvc.perform(login(merchant, "seller@example.com", "Test-merchant-credential"))
            .andExpect(status().isUnauthorized());

        var admin = new MockHttpSession();
        mvc.perform(login(admin, "admin@example.com", "Test-admin-credential"))
            .andExpect(status().isNoContent());
        var pending = mvc.perform(get(PORTAL + "/admin/merchants").session(admin))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].email").value("seller@example.com"))
            .andExpect(jsonPath("$[0].passwordHash").doesNotExist()).andReturn();
        var id = json.readTree(pending.getResponse().getContentAsString()).get(0).path("id").asText();
        var review = PORTAL + "/admin/merchants/" + id + "/review";
        mvc.perform(withCsrf(post(review), admin).contentType("application/json")
                .content("{\"decision\":\"approve\"}"))
            .andExpect(status().isNoContent());
        mvc.perform(withCsrf(post(review), admin).contentType("application/json")
                .content("{\"decision\":\"reject\"}"))
            .andExpect(status().isConflict());

        mvc.perform(login(merchant, "seller@example.com", "Test-merchant-credential"))
            .andExpect(status().isNoContent());
        mvc.perform(get(PORTAL + "/me").session(merchant))
            .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("MERCHANT"));
        mvc.perform(get(PORTAL + "/admin/merchants").session(merchant)).andExpect(status().isForbidden());
        verifyBilling(admin, merchant);
        verifyLiveOrder(admin, merchant);
        mvc.perform(withCsrf(post(PORTAL + "/logout"), merchant)).andExpect(status().isNoContent());
        mvc.perform(get(PORTAL + "/me")).andExpect(status().isUnauthorized());
    }

    private void verifyBilling(MockHttpSession admin, MockHttpSession merchant) throws Exception {
        String plans = PORTAL + "/admin/billing/plans";
        String invoices = PORTAL + "/billing/invoices";
        var plan = mvc.perform(withCsrf(post(plans), admin).contentType("application/json")
                .content("{\"name\":\"Standard\",\"interval\":\"monthly\",\"amountMinor\":12550}"))
            .andExpect(status().isCreated()).andReturn();
        var planId = json.readTree(plan.getResponse().getContentAsString()).path("id").asText();
        var invoiceBody = "{\"planId\":\"" + planId + "\"}";
        var invoice = mvc.perform(withCsrf(post(invoices), merchant).contentType("application/json").content(invoiceBody))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.amountMinor").value(12550)).andReturn();
        var invoiceId = json.readTree(invoice.getResponse().getContentAsString()).path("id").asText();
        mvc.perform(withCsrf(post(invoices), merchant).contentType("application/json").content(invoiceBody))
            .andExpect(status().isConflict());
        var reference = invoices + "/" + invoiceId + "/reference";
        mvc.perform(withCsrf(post(reference), merchant).contentType("application/json")
                .content("{\"reference\":\"BANK123456\"}"))
            .andExpect(status().isNoContent());
        var review = PORTAL + "/admin/billing/reviews/" + invoiceId;
        var approval = "{\"decision\":\"approve\",\"evidence\":\"Statement entry 42\",\"confirmedAmountMinor\":%d}";
        mvc.perform(withCsrf(post(review), merchant).contentType("application/json").content(approval.formatted(12550)))
            .andExpect(status().isForbidden());
        mvc.perform(withCsrf(post(review), admin).contentType("application/json").content(approval.formatted(12549)))
            .andExpect(status().isUnprocessableEntity());
        mvc.perform(withCsrf(post(review), admin).contentType("application/json").content(approval.formatted(12550)))
            .andExpect(status().isNoContent());
        mvc.perform(withCsrf(post(review), admin).contentType("application/json").content(approval.formatted(12550)))
            .andExpect(status().isConflict());
        mvc.perform(get(PORTAL + "/billing").session(merchant))
            .andExpect(status().isOk()).andExpect(jsonPath("$.invoices[0].status").value("PAID"))
            .andExpect(jsonPath("$.invoices[0].accessUntil").isNotEmpty());
    }

    private void verifyLiveOrder(MockHttpSession admin, MockHttpSession merchant) throws Exception {
        var account = mvc.perform(withCsrf(post(PORTAL + "/live/accounts"), merchant).contentType("application/json")
                .content("{\"payeeName\":\"Example & Co\",\"vpa\":\"example@bank\"}"))
            .andExpect(status().isCreated()).andReturn();
        var accountId = json.readTree(account.getResponse().getContentAsString()).path("id").asText();
        var body = "{\"accountId\":\"" + accountId + "\",\"clientReference\":\"live-1\",\"amountMinor\":12550}";
        var order = mvc.perform(withCsrf(post(PORTAL + "/live/orders"), merchant).contentType("application/json").content(body))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING")).andReturn();
        var id = json.readTree(order.getResponse().getContentAsString()).path("id").asText();
        var path = "/api/live/pay/" + id;
        mvc.perform(get(path)).andExpect(status().isOk())
            .andExpect(jsonPath("$.upiIntent", startsWith("upi://pay?pa=example%40bank&pn=Example%20%26%20Co")))
            .andExpect(jsonPath("$.utr").doesNotExist());
        mvc.perform(post(path + "/utr").contentType("application/json").content("{\"utr\":\"123456789012\"}"))
            .andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVIEW"))
            .andExpect(jsonPath("$.upiIntent").isEmpty());
        var review = PORTAL + "/admin/live/reviews/" + id;
        var approval = "{\"utr\":\"123456789012\",\"decision\":\"approve\",\"evidence\":\"Bank record 1\",\"verifiedAmountMinor\":12550}";
        mvc.perform(withCsrf(post(review), merchant).contentType("application/json").content(approval))
            .andExpect(status().isForbidden());
        mvc.perform(withCsrf(post(review), admin).contentType("application/json").content(approval))
            .andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
    }

    private MockHttpServletRequestBuilder login(MockHttpSession session, String email, String password) throws Exception {
        return withCsrf(post(PORTAL + "/login"), session).contentType("application/x-www-form-urlencoded")
            .param("email", email).param("password", password);
    }

    private MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request, MockHttpSession session)
            throws Exception {
        var response = mvc.perform(get(PORTAL + "/csrf").session(session)).andExpect(status().isOk()).andReturn();
        var csrf = json.readTree(response.getResponse().getContentAsString());
        return request.session(session).header(csrf.path("headerName").asText(), csrf.path("token").asText());
    }
}
