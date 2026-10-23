package com.scigraphrag.core.modules.billing.controller;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scigraphrag.core.modules.billing.service.PayosWebhookService;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class PayosWebhookControllerTest {
    @Mock private PayosWebhookService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new PayosWebhookController(service)).build();
    }

    @Test
    void forwardsExactRawJsonBytesAndReturnsProviderAcknowledgement() throws Exception {
        String body = "{\"signature\":\"abc\",\"data\":{\"orderCode\":123}}";

        mvc.perform(post("/api/v1/webhooks/payos").contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("PayOS webhook accepted"))
                .andExpect(jsonPath("$.data").doesNotExist());

        byte[] expected = body.getBytes(StandardCharsets.UTF_8);
        verify(service).receive(argThat(actual -> Arrays.equals(actual, expected)));
    }
}
