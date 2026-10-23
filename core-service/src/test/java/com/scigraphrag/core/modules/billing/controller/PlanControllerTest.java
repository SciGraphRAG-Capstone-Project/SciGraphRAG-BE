package com.scigraphrag.core.modules.billing.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import com.scigraphrag.core.modules.billing.mapper.BillingMapper;
import com.scigraphrag.core.modules.billing.service.PlanService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class PlanControllerTest {
    @Mock private PlanService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        BillingMapper mapper = Mappers.getMapper(BillingMapper.class);
        mvc = MockMvcBuilders.standaloneSetup(new PlanController(service, mapper)).build();
    }

    @Test
    void returnsContractShapedActivePlanList() throws Exception {
        UUID planId = UUID.randomUUID();
        when(service.listActivePlans())
                .thenReturn(
                        List.of(
                                new PlanService.PlanView(
                                        planId,
                                        "PRO",
                                        2,
                                        "Pro",
                                        BillingPeriod.MONTHLY,
                                        new BigDecimal("199000.0000"),
                                        "VND",
                                        500,
                                        PlanStatus.ACTIVE,
                                        List.of(
                                                new PlanService.PlanFeatureView(
                                                        "GRAPH_BUILD",
                                                        "Graph build",
                                                        true,
                                                        null,
                                                        null,
                                                        true)))));

        mvc.perform(get("/api/v1/plans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].id").value(planId.toString()))
                .andExpect(jsonPath("$.data[0].versionNumber").value(2))
                .andExpect(jsonPath("$.data[0].priceAmount").value(199000.0))
                .andExpect(jsonPath("$.data[0].includedCredits").value(500))
                .andExpect(jsonPath("$.data[0].features[0].quotaValue").doesNotExist())
                .andExpect(jsonPath("$.data[0].features[0].quotaPeriod").doesNotExist());
    }
}
