package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.TestAuth;
import com.glassehr.dataimport.DataImportService;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 근무 집계 담당자 수정 API(#315). 날짜는 가짜 값(2099년). 기본 요청자는 인사담당(hr1). */
@WebMvcTest(WorkSummaryOverrideController.class)
@Import(TestAuth.class)
class WorkSummaryOverrideControllerTest {

    private static final LocalDate D = LocalDate.of(2099, 3, 2);
    private static final String BODY =
            "{\"empId\":1,\"date\":\"2099-03-02\",\"item\":\"OVERTIME\",\"minutes\":90,\"reason\":\"신청 누락\"}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private WorkSummaryOverrideService service;

    @MockitoBean
    private WorkSummaryOverrideImportTarget importTarget;

    @MockitoBean
    private DataImportService imports;

    @Test
    void 인사담당은_수기로_고치고_요청자를_수정자로_남긴다() throws Exception {
        when(service.set("C001", 1L, D, WorkSummaryOverrideItem.OVERTIME, 90, "신청 누락", "MANUAL", "hr1"))
                .thenReturn(new WorkSummaryOverrideService.Cell(WorkSummaryOverrideItem.OVERTIME, 60, 90,
                        "신청 누락", "MANUAL", "hr1", null, false));
        mvc.perform(post("/api/attendance/daily-summaries/overrides").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valueMinutes").value(90));
    }

    @Test
    void 사유가_없으면_400() throws Exception {
        mvc.perform(post("/api/attendance/daily-summaries/overrides").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("신청 누락", "")))
                .andExpect(status().isBadRequest());
        verify(service, never()).set(any(), anyLong(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 일반_사원은_수정_취소_이력_가져오기_모두_403() throws Exception {
        mvc.perform(post("/api/attendance/daily-summaries/overrides").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/daily-summaries/overrides/cancel").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"empId\":1,\"date\":\"2099-03-02\",\"item\":\"OVERTIME\",\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/daily-summaries/overrides/history").header("X-Actor-Id", "emp1")
                        .param("empId", "1").param("date", "2099-03-02"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/imports/work-summary-overrides/template").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(multipart("/api/imports/work-summary-overrides/confirm")
                        .file(new MockMultipartFile("file", "a.csv", "text/csv", new byte[] {1}))
                        .header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        verify(service, never()).set(any(), anyLong(), any(), any(), any(), any(), any(), any());
        verify(service, never()).cancel(any(), anyLong(), any(), any(), any(), any());
        verify(imports, never()).confirm(any(), anyString(), any(), any(), any());
    }

    @Test
    void 인사담당은_이력을_본다() throws Exception {
        when(service.history("C001", 1L, D)).thenReturn(List.of());
        mvc.perform(get("/api/attendance/daily-summaries/overrides/history").param("empId", "1")
                        .param("date", "2099-03-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        verify(service).history(eq("C001"), eq(1L), eq(D));
    }
}
