package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.WorkSummaryBatchService.Setting;
import com.glassehr.attendance.WorkSummaryBatchService.SettingRequest;
import com.glassehr.attendance.WorkSummaryBatchService.View;
import com.glassehr.auth.TestAuth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 근무 집계 배치 설정 API 권한(#313). 기본 요청자는 인사담당(hr1), emp1 은 일반 사원. */
@WebMvcTest(WorkSummaryBatchController.class)
@Import(TestAuth.class)
class WorkSummaryBatchControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private WorkSummaryBatchService service;

    @Test
    void 담당자는_설정과_최근_실행_기록을_보고_저장한다() throws Exception {
        View v = new View(new Setting(true, List.of("03:00"), null, null), List.of());
        when(service.view(any())).thenReturn(v);
        mvc.perform(get("/api/attendance/work-summary-batch")).andExpect(status().isOk())
                .andExpect(jsonPath("$.setting.enabled").value(true))
                .andExpect(jsonPath("$.setting.times[0]").value("03:00"))
                .andExpect(jsonPath("$.runs").isArray());
        when(service.save(any(), eq(new SettingRequest(false, List.of("03:00", "12:00"))))).thenReturn(v);
        mvc.perform(put("/api/attendance/work-summary-batch").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false,\"times\":[\"03:00\",\"12:00\"]}")).andExpect(status().isOk());
    }

    @Test
    void 권한_없는_사용자는_403() throws Exception {
        mvc.perform(get("/api/attendance/work-summary-batch").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/attendance/work-summary-batch").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"times\":[\"03:00\"]}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
}
