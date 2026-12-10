package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.TestAuth;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 근태 현황 API 권한·다운로드 로그(#40). 값은 가짜(2099년). 기본 요청자는 인사담당(hr1). */
@WebMvcTest(AttendanceStatusController.class)
@Import(TestAuth.class)
class AttendanceStatusControllerTest {

    private static final YearMonth MARCH = YearMonth.of(2099, 3);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private PrivacyAccessLogger privacyLog;

    @MockitoBean
    private AttendanceStatusService service;

    @Test
    void 일반_사원은_내_캘린더만_보고_팀_현황과_내려받기는_거부() throws Exception {
        when(service.myMonth(any(AuthUser.class), eq(MARCH))).thenReturn(new AttendanceStatusService.MyMonth(MARCH,
                1L, "가짜사원", List.of(), new AttendanceStatusService.Totals(0, 0, 0, 0, 0)));
        mvc.perform(get("/api/attendance/status/me").param("month", "2099-03").header("X-Actor-Id", "emp1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.month").value("2099-03"));
        mvc.perform(get("/api/attendance/status/team/today").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/status/team/month").param("month", "2099-03").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/status/team/month/export").param("month", "2099-03")
                .header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        verify(service, never()).exportTeamMonth(any(), any(), any());
    }

    @Test
    void 부서장은_팀_현황을_본다() throws Exception {
        when(service.teamMonth(any(AuthUser.class), eq(10L), eq(MARCH))).thenReturn(
                new AttendanceStatusService.TeamMonth(MARCH, 10L, "가짜팀", List.of(), List.of()));
        mvc.perform(get("/api/attendance/status/team/month").param("deptId", "10").param("month", "2099-03")
                .header("X-Actor-Id", "head1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deptName").value("가짜팀"));
    }

    @Test
    void 내려받기는_대상마다_로그를_남기고_CSV를_준다() throws Exception {
        when(service.exportTeamMonth(any(AuthUser.class), eq(10L), eq(MARCH))).thenReturn(
                new AttendanceStatusService.Export("attendance-2099-03-10.csv", "﻿사번\r\n", List.of(1L, 2L)));
        mvc.perform(get("/api/attendance/status/team/month/export").param("deptId", "10").param("month", "2099-03"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("attendance-2099-03-10.csv")))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        verify(privacyLog).logEach(any(AuthUser.class), eq(List.of(1L, 2L)), eq(PrivacyAccessLog.Item.EMP_LIST),
                eq(PrivacyAccessLog.Action.DOWNLOAD), eq("/api/attendance/status/team/month/export"));
    }
}
