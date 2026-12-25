package com.glassehr.appointment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.HrAppointment.Snapshot;
import com.glassehr.auth.TestAuth;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AppointmentController.class)
@Import(TestAuth.class)
class AppointmentControllerTest {

    private static final LocalDate D = LocalDate.of(2026, 12, 1);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AppointmentService service;

    @MockitoBean
    private AppointmentBulkService bulk;

    private static AppointmentView view(boolean confirmed) {
        return new AppointmentView(7, "AP-2026-000007", "LEAVE", 1, D,
                new Snapshot(10L, "STAFF", null, EmpStatus.ACTIVE), new Snapshot(10L, "STAFF", null, EmpStatus.ON_LEAVE),
                "육아휴직", D, LocalDate.of(2027, 5, 31), confirmed, confirmed ? LocalDateTime.of(2026, 11, 13, 10, 0) : null,
                LocalDateTime.of(2026, 11, 13, 9, 0), LocalDateTime.of(2026, 11, 13, 9, 0));
    }

    private static final String LEAVE_BODY = """
            {"apptTypeCode":"LEAVE","effectiveDate":"2026-12-01","reason":%s,
             "leaveStartDate":"2026-12-01","leaveEndDate":"2027-05-31"}""";

    @Test
    void 등록은_201이고_휴직일과_이전_이후값을_돌려준다() throws Exception {
        when(service.create(eq("C001"), anyLong(), any())).thenReturn(view(false));
        mvc.perform(post("/api/employees/1/appointments").contentType(MediaType.APPLICATION_JSON)
                        .content(LEAVE_BODY.formatted("\"육아휴직\"")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.apptNo").value("AP-2026-000007"))
                .andExpect(jsonPath("$.before.status").value("ACTIVE"))
                .andExpect(jsonPath("$.after.status").value("ON_LEAVE"))
                .andExpect(jsonPath("$.leaveEndDate").value("2027-05-31"))
                .andExpect(jsonPath("$.confirmed").value(false));
        ArgumentCaptor<AppointmentRequest> req = ArgumentCaptor.forClass(AppointmentRequest.class);
        verify(service).create(eq("C001"), eq(1L), req.capture());
        assertThat(req.getValue().leaveStartDate()).isEqualTo(D);
    }

    @Test
    void 신규_입사자_발령은_201이고_사원_정보가_빠지면_400() throws Exception {
        // #446: 법인은 세션(C001)에서만 꺼낸다
        when(service.createNewHire(eq("C001"), any(), any())).thenReturn(view(false));
        String emp = """
                {"siteCode":"S01","name":"예시입사자","gender":"M","birthDate":"2000-02-29","address":"가상시 예시구 샘플로 3",
                 "jobDescription":"영업 지원","hireDate":"2026-12-01","employmentTypeCode":"REGULAR"}""";
        String appt = """
                {"apptTypeCode":"HIRE","effectiveDate":"2026-12-01","afterDeptId":10,"afterJobGradeCode":"STAFF"}""";
        mvc.perform(post("/api/appointments/new-hire").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employee\":" + emp + ",\"appointment\":" + appt + "}"))
                .andExpect(status().isCreated());
        ArgumentCaptor<AppointmentDtos.NewHireRequest> req = ArgumentCaptor.forClass(AppointmentDtos.NewHireRequest.class);
        verify(service).createNewHire(eq("C001"), req.capture(), any());
        assertThat(req.getValue().employee().name()).isEqualTo("예시입사자");
        assertThat(req.getValue().appointment().afterDeptId()).isEqualTo(10L);

        mvc.perform(post("/api/appointments/new-hire").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appointment\":" + appt + "}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/appointments/new-hire").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employee\":" + emp.replace("\"name\":\"예시입사자\",", "") + ",\"appointment\":" + appt + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 사유_필수_여부는_요청_검사가_아니라_서비스의_유형별_규칙이_정한다() throws Exception {
        // #142: @NotBlank 를 지웠다. 필수인 유형(휴직 등)은 서비스가 400 을 낸다
        when(service.create(eq("C001"), anyLong(), any()))
                .thenThrow(AppointmentException.badRequest("발령 사유를 입력해 주세요(근로기준법 제23조 제1항)"));
        for (String reason : List.of("null", "\"\"", "\"  \"")) {
            mvc.perform(post("/api/employees/1/appointments").contentType(MediaType.APPLICATION_JSON)
                            .content(LEAVE_BODY.formatted(reason)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("발령 사유를 입력해 주세요(근로기준법 제23조 제1항)"));
        }
        verify(service, org.mockito.Mockito.times(3)).create(eq("C001"), anyLong(), any());
    }

    @Test
    void 날짜_형식_오류는_400() throws Exception {
        mvc.perform(post("/api/employees/1/appointments").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"apptTypeCode\":\"TRANSFER\",\"effectiveDate\":\"2026/12/01\",\"reason\":\"r\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 확정된_발령_수정_삭제는_서비스_오류대로_409() throws Exception {
        when(service.update(eq("C001"), anyLong(), any())).thenThrow(AppointmentException.conflict("확정된 발령은 고칠 수 없어요"));
        mvc.perform(put("/api/appointments/7").contentType(MediaType.APPLICATION_JSON)
                        .content(LEAVE_BODY.formatted("\"r\"")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("확정된 발령은 고칠 수 없어요"));
        org.mockito.Mockito.doThrow(AppointmentException.conflict("지울 수 없어요")).when(service).delete(eq("C001"), eq(8L));
        mvc.perform(delete("/api/appointments/8")).andExpect(status().isConflict());
    }

    @Test
    void 확정_삭제_조회_경로() throws Exception {
        when(service.confirm(eq("C001"), eq(7L))).thenReturn(view(true));
        mvc.perform(post("/api/appointments/7/confirm"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmed").value(true))
                .andExpect(jsonPath("$.confirmedAt").value("2026-11-13T10:00:00"));
        mvc.perform(delete("/api/appointments/9")).andExpect(status().isNoContent());
        verify(service).delete(eq("C001"), eq(9L));

        when(service.search(eq("C001"), any(), any(), any(), any(), any())).thenReturn(List.of(view(false)));
        mvc.perform(get("/api/appointments").param("confirmed", "false").param("type", "LEAVE")
                        .param("from", "2026-12-01").param("deptId", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].apptId").value(7));
        verify(service).search(eq("C001"), eq(false), eq("LEAVE"), eq(D), isNull(), eq(10L));

        when(service.get(eq("C001"), eq(7L))).thenThrow(AppointmentException.notFound("발령이 없어요: 7"));
        mvc.perform(get("/api/appointments/7")).andExpect(status().is(HttpStatus.NOT_FOUND.value()));
        when(service.listByEmployee(eq("C001"), eq(1L))).thenReturn(List.of());
        mvc.perform(get("/api/employees/1/appointments")).andExpect(status().isOk());
    }
}
