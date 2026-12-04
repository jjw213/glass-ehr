package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.TestAuthUsers;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.NotConfirmableException;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.DataImportService.RowResult;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.ImportCsv;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 일괄 등록 API 권한·응답 형식(#20, 공통 부품으로 옮긴 #206). 권한 검사는 실제 AuthInterceptor 가 V013 권한표로 한다.
 * 법인은 세션에서만 꺼낸다(요청 값을 쓰지 않는다).
 */
@WebMvcTest(EmployeeImportController.class)
@Import(TestAuthUsers.class)
class EmployeeImportControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private DataImportService imports;

    @MockitoBean
    private EmployeeImportTarget target;

    private static final MockMultipartFile FILE = new MockMultipartFile("file", "employees.csv", "text/csv",
            "사업장코드*\r\nS01\r\n".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void setUp() {
        when(target.templateFileName()).thenReturn("employee-import-template.csv");
        when(imports.template(any())).thenReturn(ImportCsv.template(EmployeeImportTarget.COLUMNS));
    }

    @Test
    void 양식_내려받기는_등록_권한자만() throws Exception {
        byte[] body = mvc.perform(get("/api/employees/import/template").header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("employee-import-template.csv")))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(body, StandardCharsets.UTF_8)).contains("사업장코드*,성명*");
        mvc.perform(get("/api/employees/import/template").header(AuthInterceptor.ACTOR_ID_HEADER, "admin1"))
                .andExpect(status().isOk());
        for (String who : new String[] {"pay1", "head1", "emp1"}) {
            mvc.perform(get("/api/employees/import/template").header(AuthInterceptor.ACTOR_ID_HEADER, who))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/employees/import/template")).andExpect(status().isUnauthorized());
    }

    @Test
    void 급여담당_부서장_일반사원은_올리거나_되돌릴_수_없다() throws Exception {
        for (String who : new String[] {"pay1", "head1", "emp1"}) {
            mvc.perform(multipart("/api/employees/import/preview").file(FILE)
                            .header(AuthInterceptor.ACTOR_ID_HEADER, who))
                    .andExpect(status().isForbidden());
            mvc.perform(multipart("/api/employees/import/confirm").file(FILE)
                            .header(AuthInterceptor.ACTOR_ID_HEADER, who))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/employees/import/batches").header(AuthInterceptor.ACTOR_ID_HEADER, who))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/api/employees/import/batches/1/undo").header(AuthInterceptor.ACTOR_ID_HEADER, who))
                    .andExpect(status().isForbidden());
        }
        verify(imports, never()).preview(any(), any(), any());
        verify(imports, never()).confirm(any(), any(), any(), any(), any());
        verify(imports, never()).undo(any(), any(), anyLong(), any());
    }

    @Test
    void 미리보기는_행별_오류를_돌려준다() throws Exception {
        when(imports.preview(any(), any(), any())).thenReturn(new Preview(1, 1, false, List.of(), List.of("사업장코드", "성명"),
                List.of(new RowResult(2, Map.of("사업장코드", "S99", "성명", "예시사원"), List.of("사업장이 없어요: S99")))));
        mvc.perform(multipart("/api/employees/import/preview").file(FILE).header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.confirmable").value(false))
                .andExpect(jsonPath("$.rows[0].rowNo").value(2))
                .andExpect(jsonPath("$.rows[0].values['사업장코드']").value("S99"))
                .andExpect(jsonPath("$.rows[0].errors[0]").value("사업장이 없어요: S99"));
        verify(imports).preview(eq(target), eq("C001"), any());
    }

    @Test
    void 확정은_오류가_있으면_422와_미리보기() throws Exception {
        when(imports.confirm(any(), any(), any(), any(), any())).thenThrow(new NotConfirmableException(new Preview(1, 1,
                false, List.of(), List.of(), List.of(new RowResult(2, Map.of(), List.of("성명을 입력해 주세요"))))));
        mvc.perform(multipart("/api/employees/import/confirm").file(FILE).header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").exists())
                .andExpect(jsonPath("$.preview.errorRows").value(1))
                .andExpect(jsonPath("$.preview.rows[0].errors[0]").value("성명을 입력해 주세요"));
    }

    @Test
    void 확정은_201이고_요청자와_법인은_서버가_확인한_세션() throws Exception {
        when(imports.confirm(any(), any(), any(), any(), any())).thenReturn(new Confirmed(7, 1, List.of("S01-2026-001")));
        mvc.perform(multipart("/api/employees/import/confirm").file(FILE).param("enterCd", "C002")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, "hr1").header("X-Actor-Role", "admin"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.batchId").value(7))
                .andExpect(jsonPath("$.labels[0]").value("S01-2026-001"));
        ArgumentCaptor<RequestActor> actor = ArgumentCaptor.forClass(RequestActor.class);
        verify(imports).confirm(eq(target), eq("C001"), any(), eq("employees.csv"), actor.capture());
        assertThat(actor.getValue().actorId()).isEqualTo("hr1");
        assertThat(actor.getValue().role()).isEqualTo(RequestActor.Role.HR);
    }

    @Test
    void 묶음_목록과_되돌리기는_세션_법인으로_하고_거부는_서비스_상태코드() throws Exception {
        when(imports.batches(any(), any())).thenReturn(List.of(new BatchView(7, "EMPLOYEE", "employees.csv", 2, "APPLIED",
                "hr1", LocalDateTime.of(2026, 3, 2, 9, 0), null, null)));
        mvc.perform(get("/api/employees/import/batches").header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].batchId").value(7))
                .andExpect(jsonPath("$[0].status").value("APPLIED"));
        verify(imports).batches(target, "C001");

        when(imports.undo(any(), any(), eq(7L), any())).thenReturn(new BatchView(7, "EMPLOYEE", "employees.csv", 2,
                "UNDONE", "hr1", LocalDateTime.of(2026, 3, 2, 9, 0), "hr1", LocalDateTime.of(2026, 3, 2, 10, 0)));
        mvc.perform(post("/api/employees/import/batches/7/undo").header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNDONE"));
        verify(imports).undo(eq(target), eq("C001"), eq(7L), any());

        when(imports.undo(any(), any(), eq(8L), any()))
                .thenThrow(new DataImportException(HttpStatus.NOT_FOUND, "가져오기 기록이 없어요"));
        mvc.perform(post("/api/employees/import/batches/8/undo").header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("가져오기 기록이 없어요"));
        when(imports.undo(any(), any(), eq(9L), any()))
                .thenThrow(new DataImportException(HttpStatus.CONFLICT, "이미 되돌린 가져오기예요"));
        mvc.perform(post("/api/employees/import/batches/9/undo").header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isConflict());
    }

    @Test
    void 파일_칸이_없으면_400() throws Exception {
        mvc.perform(multipart("/api/employees/import/preview").header(AuthInterceptor.ACTOR_ID_HEADER, "hr1"))
                .andExpect(status().isBadRequest());
    }
}
