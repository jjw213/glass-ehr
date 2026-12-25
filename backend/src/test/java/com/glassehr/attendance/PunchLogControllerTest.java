package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.TestAuth;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 타각 기록 조회 API(#394) 조회 기록·좌표 미포함. 값은 가짜(2099년). 기본 요청자는 인사담당(hr1). */
@WebMvcTest(PunchLogController.class)
@Import(TestAuth.class)
class PunchLogControllerTest {

    private static final LocalDate D = LocalDate.of(2099, 3, 2);
    private static final String PATH = "/api/attendance/status/punches";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private PrivacyAccessLogger privacyLog;

    @MockitoBean
    private PunchLogService service;

    /** TestAuth의 조회 기록 mock은 테스트끼리 공유되므로 매번 호출 기록을 비운다. */
    @org.junit.jupiter.api.BeforeEach
    void clearLog() {
        org.mockito.Mockito.clearInvocations(privacyLog);
    }

    private static PunchLogService.PunchView view(long id, long empId, String geo) {
        LocalDateTime at = D.atTime(9, 0);
        return new PunchLogService.PunchView(id, empId, "E00" + empId, "가짜" + empId, "가짜팀", D, at, "IN",
                "MOBILE_WEB", geo, 850, 20, false, null, false);
    }

    @Test
    void 다른_사람_기록이_보이면_사원마다_조회_기록을_남기고_좌표는_응답에_없다() throws Exception {
        when(service.search(any(AuthUser.class), any(), eq(0))).thenReturn(new PunchLogService.Page(
                List.of(view(1, 2L, "OUTSIDE"), view(2, 3L, "UNCERTAIN")), 2, 0, 50, "ALL", List.of(),
                List.of(2L, 3L)));
        mvc.perform(get(PATH).param("from", "2099-03-02").param("to", "2099-03-08")
                        .param("geo", "OUTSIDE", "UNCERTAIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].geoStatus").value("OUTSIDE"))
                .andExpect(jsonPath("$.rows[0].distanceM").value(850))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.viewedEmpIds").doesNotExist())
                .andExpect(content().string(Matchers.not(Matchers.containsStringIgnoringCase("latitude"))))
                .andExpect(content().string(Matchers.not(Matchers.containsStringIgnoringCase("longitude"))));
        verify(privacyLog).logEach(any(AuthUser.class), eq(List.of(2L, 3L)), eq(PrivacyAccessLog.Item.EMP_LIST),
                eq(PrivacyAccessLog.Action.VIEW), eq(PATH));
    }

    @Test
    void 본인_기록만_보면_조회_기록을_남기지_않는다() throws Exception {
        when(service.search(any(AuthUser.class), any(), anyInt())).thenReturn(new PunchLogService.Page(
                List.of(view(1, 1L, "INSIDE")), 1, 0, 50, "SELF", List.of(), List.of()));
        mvc.perform(get(PATH).param("from", "2099-03-02").param("to", "2099-03-02").header("X-Actor-Id", "emp1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("SELF"));
        verify(privacyLog, never()).logEach(any(), anyList(), any(), any(), anyString());
    }

    @Test
    void 내려받기는_파일_전에_대상마다_다운로드_기록을_남긴다() throws Exception {
        when(service.export(any(AuthUser.class), any())).thenReturn(new PunchLogService.Export(
                "punches-2099-03-02-2099-03-08.csv", "﻿근무일\r\n", List.of(2L, 3L)));
        mvc.perform(get(PATH + "/export").param("from", "2099-03-02").param("to", "2099-03-08"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        Matchers.containsString("punches-2099-03-02-2099-03-08.csv")))
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
        verify(privacyLog).logEach(any(AuthUser.class), eq(List.of(2L, 3L)), eq(PrivacyAccessLog.Item.EMP_LIST),
                eq(PrivacyAccessLog.Action.DOWNLOAD), eq(PATH + "/export"));
    }

    @Test
    void 좌표를_열면_사유와_타각_id를_조회_기록에_남기고_응답은_저장하지_않는다() throws Exception {
        when(service.location(any(AuthUser.class), eq(7L), eq("반경 밖 이의 확인"))).thenReturn(
                new PunchLogService.LocationView(7L, 2L, "AVAILABLE", new java.math.BigDecimal("1.234567"),
                        new java.math.BigDecimal("2.345678"), 20, D.atTime(9, 0), 850, true,
                        new PunchLogService.SiteCircle(1.23, 2.34, 300), 2L, "반경 밖 이의 확인"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(PATH + "/7/location")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"반경 밖 이의 확인\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latitude").value(1.234567))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.mapEnabled").value(true))
                .andExpect(jsonPath("$.site.radiusM").value(300))
                .andExpect(jsonPath("$.logEmpId").doesNotExist())
                .andExpect(jsonPath("$.reason").doesNotExist())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));
        verify(privacyLog).logWithReason(any(AuthUser.class), eq(2L), eq(7L), eq("반경 밖 이의 확인"),
                eq(PrivacyAccessLog.Item.PUNCH_LOCATION), eq(PrivacyAccessLog.Result.SUCCESS),
                eq(PATH + "/7/location"));
    }

    @Test
    void 좌표_권한이_없으면_403이고_조회_기록은_남기지_않는다() throws Exception {
        when(service.location(any(AuthUser.class), eq(7L), any())).thenThrow(new AttendanceException(
                org.springframework.http.HttpStatus.FORBIDDEN, "타각 좌표를 볼 권한이 없어요", List.of()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(PATH + "/7/location")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"반경 밖 이의 확인\"}"))
                .andExpect(status().isForbidden());
        verify(privacyLog, never()).logWithReason(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 본인_좌표는_조회_기록을_남기지_않는다() throws Exception {
        when(service.location(any(AuthUser.class), eq(7L), any())).thenReturn(new PunchLogService.LocationView(7L,
                1L, "PURGED", null, null, 20, D.atTime(9, 0), 850, false, null, null, null));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(PATH + "/7/location")
                        .header("X-Actor-Id", "emp1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PURGED"));
        verify(privacyLog, never()).logWithReason(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 범위_밖이면_서비스의_403을_그대로_준다() throws Exception {
        when(service.search(any(AuthUser.class), any(), anyInt())).thenThrow(new AttendanceException(
                org.springframework.http.HttpStatus.FORBIDDEN, "이 부서의 타각 기록을 볼 권한이 없어요", List.of()));
        mvc.perform(get(PATH).param("from", "2099-03-02").param("to", "2099-03-08").param("deptId", "20")
                        .header("X-Actor-Id", "head1"))
                .andExpect(status().isForbidden());
        verify(privacyLog, never()).logEach(any(), anyList(), any(), any(), anyString());
    }
}
