package com.glassehr.ops;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpsTerminationControllerTest {

    @Test
    void HEAD_요청은_일회용_내려받기를_소진하지_않는다() throws Exception {
        TenantTerminationService service = mock(TenantTerminationService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new OpsTerminationController(service)).build();

        mvc.perform(head("/api/ops/tenant-exports/test-token"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"));

        verifyNoInteractions(service);
    }
}
