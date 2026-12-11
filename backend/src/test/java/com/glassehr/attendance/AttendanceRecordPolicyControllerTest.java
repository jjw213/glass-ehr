package com.glassehr.attendance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.AttendanceRecordPolicyService.Applied;
import com.glassehr.attendance.AttendanceRecordPolicyService.EndCheck;
import com.glassehr.attendance.AttendanceRecordPolicyService.EndRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.PolicyList;
import com.glassehr.attendance.AttendanceRecordPolicyService.Uncovered;
import com.glassehr.attendance.AttendanceRecordPolicyService.UncoveredPerson;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.auth.TestAuth;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 근태 실적 기준 API 권한(#284). 기본 요청자는 인사담당(hr1, V089 로 전용 권한 있음), emp1 은 일반 사원. */
@WebMvcTest(AttendanceRecordPolicyController.class)
@Import(TestAuth.class)
class AttendanceRecordPolicyControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AttendanceRecordPolicyService service;

    @Test
    void 담당자는_목록과_직원별_적용_정책을_본다() throws Exception {
        when(service.list(any())).thenReturn(new PolicyList(LocalDate.of(2026, 12, 11), null, true, List.of()));
        mvc.perform(get("/api/attendance/record-policies")).andExpect(status().isOk())
                .andExpect(jsonPath("$.policies").isArray());
        VersionView v = new VersionView(LocalDate.of(2000, 1, 1), "기본 정책", null, null, RecordMode.SCHEDULE, null,
                false, 0, false, 0, false, true, null, "V089", null);
        when(service.resolve(any(), eq(5L), eq(LocalDate.of(2026, 12, 1))))
                .thenReturn(new Applied(5, LocalDate.of(2026, 12, 1), 1L, true, v));
        mvc.perform(get("/api/attendance/record-policies/applied").param("empId", "5").param("date", "2026-12-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.defaultPolicy").value(true))
                .andExpect(jsonPath("$.version.recordMode").value("SCHEDULE"));
    }

    @Test
    void 정책별_인원과_겹침_미리보기() throws Exception {
        when(service.coverage(any(), any())).thenReturn(new AttendanceRecordPolicyService.Coverage(
                LocalDate.of(2026, 12, 11), 3, 0, List.of(), List.of("우선순위 10은(는) 이미 쓰고 있어요")));
        mvc.perform(post("/api/attendance/record-policies/coverage").contentType(MediaType.APPLICATION_JSON)
                .content("{\"draft\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.employees").value(3))
                .andExpect(jsonPath("$.warnings[0]").exists());
        mvc.perform(post("/api/attendance/record-policies/coverage").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 권한_없는_사용자는_403() throws Exception {
        mvc.perform(get("/api/attendance/record-policies").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/record-policies/applied").param("empId", "5").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/record-policies").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/record-policies/1/versions").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        // #310 종료·삭제·점검·정책 없는 사원·기본 정책 만들기
        mvc.perform(post("/api/attendance/record-policies/1/end").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"effectiveTo\":\"2027-01-01\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/attendance/record-policies/1").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/record-policies/1/end-check").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/attendance/record-policies/uncovered").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/attendance/record-policies/default").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void 종료_삭제_점검() throws Exception {
        mvc.perform(delete("/api/attendance/record-policies/2")).andExpect(status().isNoContent());
        verify(service).delete(any(), eq(2L));

        doThrow(AttendanceException.conflict("이미 적용된 적이 있는 정책은 지울 수 없어요")).when(service).delete(any(), eq(3L));
        mvc.perform(delete("/api/attendance/record-policies/3")).andExpect(status().isConflict());

        when(service.end(any(), eq(3L), eq(new EndRequest(LocalDate.of(2027, 1, 1), "폐지"))))
                .thenThrow(AttendanceException.badRequest("종료일은 마감된 근태 월 이전으로 둘 수 없어요"));
        mvc.perform(post("/api/attendance/record-policies/3/end").contentType(MediaType.APPLICATION_JSON)
                .content("{\"effectiveTo\":\"2027-01-01\",\"reason\":\"폐지\"}")).andExpect(status().isBadRequest());

        when(service.endCheck(any(), eq(1L), eq(LocalDate.of(2027, 1, 1)))).thenReturn(new EndCheck(
                LocalDate.of(2027, 1, 1), 1L, true, false, "안 걸리는 재직 사원이 1명", new Uncovered(
                        LocalDate.of(2027, 1, 1), 1, List.of(new UncoveredPerson(3L, "E003", "예시사원03", "예시본부")))));
        mvc.perform(get("/api/attendance/record-policies/1/end-check").param("date", "2027-01-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(false))
                .andExpect(jsonPath("$.uncovered.people[0].deptName").value("예시본부"));
    }

    @Test
    void 마감_달_이전_시작일_거부는_400() throws Exception {
        when(service.create(any(), any())).thenThrow(AttendanceException.badRequest("적용 시작일은 마감된 근태 월 이전으로 둘 수 없어요"));
        mvc.perform(post("/api/attendance/record-policies").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"현장직\",\"priority\":1,\"recordMode\":\"PUNCH\",\"missingPunch\":\"ABSENT\","
                        + "\"effectiveFrom\":\"2026-10-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("적용 시작일은 마감된 근태 월 이전으로 둘 수 없어요"));
        verify(service).create(any(), any());
    }
}
