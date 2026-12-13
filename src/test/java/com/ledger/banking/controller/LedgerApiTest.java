package com.ledger.banking.controller;

import com.ledger.banking.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** HTTP status codes and response shape for the main flows. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LedgerApiTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setup() {
        TestDatabase.reset(jdbc);
    }

    @Test
    void transferFlowWithRetryKeyReuseAndCurrencyMismatch() throws Exception {
        String alice = createAccount("Alice", "USD");
        String bob = createAccount("Bob", "USD");
        String ravi = createAccount("Ravi", "INR");

        mvc.perform(post("/api/accounts/{id}/deposit", alice).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 100.00, \"idempotencyKey\": \"dep-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newBalance").value(100.0))
                .andExpect(jsonPath("$.replayed").value(false));

        String transfer = "{\"toAccountId\": \"" + bob + "\", \"amount\": 30.00, \"idempotencyKey\": \"txn-1\"}";
        mvc.perform(post("/api/accounts/{id}/transfers", alice).contentType(MediaType.APPLICATION_JSON).content(transfer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(false));

        // Retry of the same request: original result, flagged as replayed
        mvc.perform(post("/api/accounts/{id}/transfers", alice).contentType(MediaType.APPLICATION_JSON).content(transfer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.fromAccountBalance").value(70.0));

        // Same key, different amount: rejected
        mvc.perform(post("/api/accounts/{id}/transfers", alice).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountId\": \"" + bob + "\", \"amount\": 5.00, \"idempotencyKey\": \"txn-1\"}"))
                .andExpect(status().isUnprocessableContent());

        mvc.perform(post("/api/accounts/{id}/transfers", alice).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountId\": \"" + ravi + "\", \"amount\": 5.00, \"idempotencyKey\": \"txn-fx\"}"))
                .andExpect(status().isUnprocessableContent());

        mvc.perform(get("/api/accounts/{id}/balance", alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(70.0));
    }

    @Test
    void badInputIsA400NotA500() throws Exception {
        String alice = createAccount("Alice", "USD");

        mvc.perform(post("/api/accounts/{id}/deposit", alice).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 10.00}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"\", \"accountType\": \"CHECKING\", \"currency\": \"USD\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"X\", \"accountType\": \"EXTERNAL\", \"currency\": \"USD\"}"))
                .andExpect(status().isBadRequest());
    }

    private String createAccount(String owner, String currency) throws Exception {
        String body = mvc.perform(post("/api/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"" + owner + "\", \"accountType\": \"CHECKING\", "
                                + "\"currency\": \"" + currency + "\"}"))   // overdraftEnabled omitted on purpose
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(body);
        assertThat(node.get("overdraftEnabled").asBoolean()).isFalse();
        return node.get("accountId").asString();
    }
}
