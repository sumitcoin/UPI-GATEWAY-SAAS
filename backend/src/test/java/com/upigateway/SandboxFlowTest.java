package com.upigateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:gateway-test",
    "gateway.api-key=test_key_integration",
    "gateway.api-secret=integration-only"
})
@AutoConfigureMockMvc
class SandboxFlowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;

    @Test
    void createsLooksUpAndSimulatesAnOrderExactlyOnce() throws Exception {
        String body = """
            {"client_order_id":"purchase_1","amount":"125.50"}
            """;
        mvc.perform(post("/api/v1/orders").contentType("application/json").content(body))
            .andExpect(status().isUnauthorized());
        var created = create(body).andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.amount").value("125.50"))
            .andExpect(jsonPath("$.data.status").value("pending")).andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsString()).at("/data/order_id").asText();
        create(body).andExpect(status().isConflict());

        mvc.perform(get("/api/v1/orders/purchase_1").header("X-Api-Key", "test_key_integration")
                .header("X-Api-Secret", "integration-only"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.order_id").value(id));

        mvc.perform(get("/api/sandbox/pay/" + id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.test").value(true));
        mvc.perform(post("/api/sandbox/pay/" + id + "/simulate").contentType("application/json")
                .content("{\"outcome\":\"invalid_reference\"}"))
            .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/sandbox/pay/" + id + "/simulate").contentType("application/json")
                .content("{\"outcome\":\"success\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("paid"));
        mvc.perform(post("/api/sandbox/pay/" + id + "/simulate").contentType("application/json")
                .content("{\"outcome\":\"failed\"}"))
            .andExpect(status().isConflict());
    }

    @Test
    void rejectsInvalidAmount() throws Exception {
        create("{\"client_order_id\":\"invalid\",\"amount\":0.99}").andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.ResultActions create(String body) throws Exception {
        return mvc.perform(post("/api/v1/orders").header("X-Api-Key", "test_key_integration")
            .header("X-Api-Secret", "integration-only").contentType("application/json").content(body));
    }
}
