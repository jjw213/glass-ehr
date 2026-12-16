package com.glassehr.hrrecord;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.PrivacyAccessLog.Action;
import com.glassehr.auth.PrivacyAccessLog.Item;
import com.glassehr.auth.PrivacyAccessLog.Result;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.TestAuth;
import com.glassehr.auth.TestAuthUsers;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 가족·학력·자격 API 권한 (#292). 조회 권한(인사 = 남의 기록, 일반 사원 = 본인만)과 만료 앞 자격 목록(인사 전용)을 본다.
 * 권한표는 TestAuthUsers 가 V013 app_role_permission 을 그대로 읽고, 서비스는 Mockito mock 이라法人 격리는 HrRecordServiceTest 가 검사한다.
 */
@WebMvcTest(HrRecordController.class)
@Import(TestAuth.class)
class HrRecordControllerTest {

    private static final long EMP_EMP = TestAuthUsers.EMP_EMP; // emp1 = 일반 사원(emp 5)
    private static final long OTHER_EMP = 999L;

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private HrRecordService service;

    @MockitoBean
    private PrivacyAccessLogger privacyLog;

    @Test
    void 사원별_조회_결과와_접근자를_기록한다() throws Exception {
        for (String resource : List.of("family-records", "educations", "licenses", "record-changes")) {
            String path = "/api/employees/" + OTHER_EMP + "/" + resource;
            mvc.perform(get(path)).andExpect(status().isOk());
            verify(privacyLog).log(argThat(user -> user.loginId().equals("hr1")), eq(OTHER_EMP),
                    eq(Item.EMP_PERSONAL), eq(Action.VIEW), eq(Result.SUCCESS), eq(path));
            mvc.perform(get(path).header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
            verify(privacyLog).log(argThat(user -> user.loginId().equals("emp1")), eq(OTHER_EMP),
                    eq(Item.EMP_PERSONAL), eq(Action.VIEW), eq(Result.DENIED), eq(path));
        }
    }

    @Test
    void 대상_사원이_없으면_조회_실패를_기록한다() throws Exception {
        when(service.listChanges(anyString(), eq(OTHER_EMP))).thenThrow(HrRecordException.notFound("사원이 없어요"));
        String path = "/api/employees/" + OTHER_EMP + "/record-changes";
        mvc.perform(get(path)).andExpect(status().isNotFound());
        verify(privacyLog).log(argThat(user -> user.loginId().equals("hr1")), eq(OTHER_EMP),
                eq(Item.EMP_PERSONAL), eq(Action.VIEW), eq(Result.NOT_FOUND), eq(path));
    }

    @Test
    void 인사담당은_남의_가족_학력_자격_목록을_본다() throws Exception {
        when(service.listFamily(anyString(), anyLong())).thenReturn(List.of());
        when(service.listEducation(anyString(), anyLong())).thenReturn(List.of());
        when(service.listLicense(anyString(), anyLong())).thenReturn(List.of());
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/family-records")).andExpect(status().isOk());
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/educations")).andExpect(status().isOk());
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/licenses")).andExpect(status().isOk());
    }

    @Test
    void 일반_사원은_본인_기록만_보고_남의_기록은_403() throws Exception {
        when(service.listFamily(anyString(), anyLong())).thenReturn(List.of());
        // 본인(emp 5) → 통과
        mvc.perform(get("/api/employees/" + EMP_EMP + "/family-records").header("X-Actor-Id", "emp1"))
                .andExpect(status().isOk());
        // 남의 empId → 403. 서비스까지 가지 않아야 한다
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/family-records").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/educations").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/licenses").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/employees/" + OTHER_EMP + "/record-changes").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        verify(service, never()).listFamily(anyString(), org.mockito.ArgumentMatchers.eq(OTHER_EMP));
    }

    @Test
    void 만료_앞_자격_목록은_인사_전용() throws Exception {
        when(service.expiringLicenses(anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());
        mvc.perform(get("/api/licenses/expiring").param("days", "30")).andExpect(status().isOk());
        mvc.perform(get("/api/licenses/expiring").param("days", "30").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 만료_자격은_사원별로_한번씩_기록하고_권한_거부도_기록한다() throws Exception {
        String path = "/api/licenses/expiring";
        var row = new HrRecordDtos.ExpiringLicenseView(1L, OTHER_EMP, "TEST", "테스트", "T", "종류", "자격",
                java.time.LocalDate.of(2026, 12, 31), 1L);
        when(service.expiringLicenses(anyString(), org.mockito.ArgumentMatchers.any(), eq(30)))
                .thenReturn(List.of(row, row));
        mvc.perform(get(path)).andExpect(status().isOk());
        verify(privacyLog).logEach(argThat(user -> user.loginId().equals("hr1")), eq(List.of(OTHER_EMP)),
                eq(Item.EMP_PERSONAL), eq(Action.VIEW), eq(path));
        mvc.perform(get(path).header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        verify(privacyLog).log(argThat(user -> user.loginId().equals("emp1")), isNull(),
                eq(Item.EMP_PERSONAL), eq(Action.VIEW), eq(Result.DENIED), eq(path));
    }

    @Test
    void 만료_조회_일수는_0부터_365까지() throws Exception {
        mvc.perform(get("/api/licenses/expiring").param("days", "0")).andExpect(status().isOk());
        mvc.perform(get("/api/licenses/expiring").param("days", "366")).andExpect(status().isBadRequest());
    }
}