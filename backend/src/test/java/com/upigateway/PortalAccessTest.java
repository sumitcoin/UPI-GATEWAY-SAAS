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

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:portal-test",
    "gateway.admin.email=admin@example.com",
    "gateway.admin.password=Test-admin-credential"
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
        mvc.perform(withCsrf(post(PORTAL + "/logout"), merchant)).andExpect(status().isNoContent());
        mvc.perform(get(PORTAL + "/me")).andExpect(status().isUnauthorized());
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
