package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.TestAuth;
import com.glassehr.document.DocumentDtos.IssueView;
import com.glassehr.document.DocumentService;
import org.springframework.http.HttpStatus;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 연차 사용 촉진 통지 API 권한·입력 검사. 기본 요청자는 인사담당(hr1), emp1 은 일반 사원(emp 5). */
@WebMvcTest(AnnualLeavePromotionController.class)
@Import(TestAuth.class)
class AnnualLeavePromotionControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AnnualLeavePromotionService service;

    @MockitoBean
    private PrivacyAccessLogger privacyLog;

    private static final String PDF = "/api/attendance/annual-leave-promotions/notices/7/pdf";

    @Test
    void 통지문_다운로드는_발급_대상_사원을_기록한다() throws Exception {
        IssueView issue = new IssueView(9L, "TEST", 1L, 1L, null, null, 5L, null, null, null, null, null, null);
        when(service.noticePdf(any(), eq(7L))).thenReturn(new DocumentService.Download(issue, new byte[]{1}));
        mvc.perform(get(PDF)).andExpect(status().isOk());
        verify(privacyLog).log(any(), eq(5L), eq(PrivacyAccessLog.Item.EMP_PERSONAL),
                eq(PrivacyAccessLog.Action.DOWNLOAD), eq(PrivacyAccessLog.Result.SUCCESS), eq(PDF));
    }

    @Test
    void 다른_사원의_통지문_다운로드_거부를_기록한다() throws Exception {
        when(service.noticePdf(any(), eq(7L))).thenThrow(new AttendanceException(HttpStatus.FORBIDDEN, "거부", List.of()));
        mvc.perform(get(PDF).header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        verify(privacyLog).log(any(), eq(null), eq(PrivacyAccessLog.Item.EMP_PERSONAL),
                eq(PrivacyAccessLog.Action.DOWNLOAD), eq(PrivacyAccessLog.Result.DENIED), eq(PDF));
    }

    @Test
    void 인사담당은_미통지자_목록을_본다() throws Exception {
        when(service.targets(any(), eq(true))).thenReturn(List.of());
        mvc.perform(get("/api/attendance/annual-leave-promotions/targets").param("overdueOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        verify(service).targets(any(), eq(true));
    }

    @Test
    void 일반_사원은_대상_목록과_발송을_못_한다() throws Exception {
        mvc.perform(get("/api/attendance/annual-leave-promotions/targets").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/annual-leave-promotions/notices").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"empId\":5,\"track\":\"ONE_YEAR_OR_MORE\",\"useEndDate\":\"2099-12-31\","
                                + "\"stage\":\"FIRST\",\"deliveryMethod\":\"PAPER\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 발송_요청은_필수값을_검사한다() throws Exception {
        mvc.perform(post("/api/attendance/annual-leave-promotions/notices").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"empId\":5,\"track\":\"ONE_YEAR_OR_MORE\",\"stage\":\"FIRST\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 사원은_본인_현황을_보고_사용_시기를_제출한다() throws Exception {
        when(service.forEmployee(any(), eq(5L))).thenReturn(List.of());
        mvc.perform(get("/api/attendance/annual-leave-promotions").header("X-Actor-Id", "emp1").param("empId", "5"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/attendance/annual-leave-promotions/notices/7/plan").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"useDates\":[\"2099-08-01\"]}"))
                .andExpect(status().isOk());
        verify(service).submitPlan(any(), eq(7L), any());
        mvc.perform(post("/api/attendance/annual-leave-promotions/notices/7/plan").header("X-Actor-Id", "emp1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"useDates\":[]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 수신_확인은_본문_없이도_받는다() throws Exception {
        mvc.perform(post("/api/attendance/annual-leave-promotions/notices/7/receipt").header("X-Actor-Id", "emp1"))
                .andExpect(status().isOk());
        verify(service).receive(any(), anyLong(), eq(null));
    }
}
