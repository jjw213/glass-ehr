package com.glassehr.hrcard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.contract.EmploymentContract;
import com.glassehr.contract.EmploymentContractRepository;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentService;
import com.glassehr.employee.EmpRrn;
import com.glassehr.employee.EmpRrnRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeException;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.Rrn;
import com.glassehr.employee.RrnAccessLog;
import com.glassehr.employee.RrnAccessLogger;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.RrnService;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.hrrecord.HrEducationRepository;
import com.glassehr.hrrecord.HrFamilyRepository;
import com.glassehr.hrrecord.HrLicenseRepository;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 인사기록카드 출력: 마스킹·원문 권한·주민등록번호 조회 로그·출력 기록·법인 격리(#295). 값은 모두 가짜. */
class HrCardServiceTest {

    private static final String A = "AAA";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 10, 0);

    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final EmploymentContractRepository contracts = mock(EmploymentContractRepository.class);
    private final EmpRrnRepository rrnRows = mock(EmpRrnRepository.class);
    private final TenantRrnKeys keys = mock(TenantRrnKeys.class);
    private final RrnAccessLogger accessLogger = mock(RrnAccessLogger.class);
    private final HrCardStore store = mock(HrCardStore.class);
    private final DocumentService documents = mock(DocumentService.class);
    private final HrCardService service = new HrCardService(employees, mock(HrFamilyRepository.class),
            mock(HrEducationRepository.class), mock(HrLicenseRepository.class), contracts,
            new RrnService(rrnRows, mock(RrnCrypto.class), keys, accessLogger), store, documents, CLOCK);

    private static AuthUser user(String role, Permission... perms) {
        return new AuthUser("t1", A, A, "u1", 1L, Set.of(role), Set.of(perms), Set.of(), "127.0.0.1");
    }

    private static final AuthUser HR = user(AuthUser.ROLE_HR, Permission.EMP_READ_ALL, Permission.RRN_REVEAL);
    /** 사원 조회 권한은 있지만 인사·급여 담당이 아닌 사용자. */
    private static final AuthUser VIEWER = user(AuthUser.ROLE_EMPLOYEE, Permission.EMP_READ_ALL);

    private static final AuthUser PERSONAL_VIEWER = user(AuthUser.ROLE_EMPLOYEE, Permission.EMP_READ_ALL,
            Permission.EMP_PERSONAL_VIEW);

    private Employee emp(long id, String empNo) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(empNo);
        when(e.getName()).thenReturn("예시" + id);
        when(employees.findByEnterCdAndEmpId(A, id)).thenReturn(Optional.of(e));
        EmpRrn row = mock(EmpRrn.class);
        when(row.getRrnMasked()).thenReturn("900101-1******");
        when(rrnRows.findByEnterCdAndEmpId(A, id)).thenReturn(Optional.of(row));
        when(keys.open(row)).thenReturn(Rrn.parse("900101-1000000"));
        return e;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> renderedDocs() {
        ArgumentCaptor<List<Map<String, Object>>> docs = ArgumentCaptor.forClass(List.class);
        verify(documents).renderUnstored(eq(A), eq(DocKind.HR_CARD), docs.capture(), anyString(), eq("u1"));
        return docs.getValue();
    }

    @Test
    void 일괄_출력에서_인적사항은_권한이_없으면_본인만_표시한다() {
        Employee self = emp(1L, "E001");
        Employee other = emp(2L, "E002");
        var date = NOW.toLocalDate();
        for (Employee e : List.of(self, other)) {
            when(e.getBirthDate()).thenReturn(date);
            when(e.getAddress()).thenReturn("예시주소");
        }
        when(employees.findByEnterCdAndEmpIdIn(eq(A), any())).thenReturn(List.of(self, other));
        service.printBatch(VIEWER, new HrCardService.BatchTarget(List.of(1L, 2L), null, false),
                HrCardService.OutputKind.MERGED, false);
        var docs = renderedDocs();
        assertThat(docs.get(0)).containsEntry("employee.birthDate", date).containsEntry("employee.address", "예시주소");
        assertThat(docs.get(1)).containsEntry("employee.birthDate", null).containsEntry("employee.address", null);
        assertThat(docs.get(0)).containsEntry("employee.rrn", "900101-1******");
        assertThat(docs.get(1)).containsEntry("employee.rrn", null);
        verify(rrnRows, never()).findByEnterCdAndEmpId(A, 2L);
    }

    @Test
    void 계약_공백기에는_직전_계약을_표시하고_미래_계약만_있으면_요약을_생략한다() {
        Employee first = emp(1L, "E001");
        Employee second = emp(2L, "E002");
        when(employees.findByEnterCdAndEmpIdIn(eq(A), any())).thenReturn(List.of(first, second));
        var today = NOW.toLocalDate();
        EmploymentContract past = mock(EmploymentContract.class);
        when(past.getStartDate()).thenReturn(today.minusMonths(1));
        when(past.getEndDate()).thenReturn(today.minusDays(1));
        var terms = mock(EmploymentContract.Terms.class);
        when(terms.workPlace()).thenReturn("이전 근무지");
        when(past.terms()).thenReturn(terms);
        EmploymentContract future = mock(EmploymentContract.class);
        when(future.getStartDate()).thenReturn(today.plusDays(1));
        when(contracts.findByEnterCdAndEmpIdOrderByStartDateAsc(A, 1L)).thenReturn(List.of(past, future));
        when(contracts.findByEnterCdAndEmpIdOrderByStartDateAsc(A, 2L)).thenReturn(List.of(future));

        service.printBatch(VIEWER, new HrCardService.BatchTarget(List.of(1L, 2L), null, false),
                HrCardService.OutputKind.MERGED, false);

        var docs = renderedDocs();
        assertThat(docs.get(0)).containsEntry("contract.workPlace", "이전 근무지");
        assertThat(docs.get(1)).doesNotContainKey("contract.period");
    }

    @Test
    void 원문_권한이_회수된_인사와_급여_담당자는_복호화할_수_없다() {
        emp(5L, "E005");
        for (String role : List.of(AuthUser.ROLE_HR, AuthUser.ROLE_PAYROLL)) {
            AuthUser denied = user(role, Permission.EMP_READ_ALL, Permission.EMP_PERSONAL_VIEW);
            assertThatThrownBy(() -> service.printOne(denied, 5L, true))
                    .isInstanceOfSatisfying(EmployeeException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        verify(keys, never()).open(any());
        verify(accessLogger, times(2)).log(eq(A), any(), eq(5L), eq(RrnAccessLog.Purpose.HR_CARD_PRINT),
                eq(RrnAccessLog.Result.DENIED), any());
    }

    @Test
    void 원문_일괄_출력에서_미등록_사원도_출력_기록을_남긴다() {
        Employee first = emp(1L, "E001");
        Employee second = emp(2L, "E002");
        when(rrnRows.findByEnterCdAndEmpId(A, 1L)).thenReturn(Optional.empty());
        when(employees.findByEnterCdAndEmpIdIn(eq(A), any())).thenReturn(List.of(first, second));
        service.printBatch(HR, new HrCardService.BatchTarget(List.of(1L, 2L), null, false),
                HrCardService.OutputKind.MERGED, true);
        assertThat(renderedDocs()).extracting(d -> d.get("employee.rrn"))
                .containsExactly(HrCardService.RRN_NONE, "900101-1000000");
        verify(accessLogger).log(eq(A), any(), eq(1L), eq(RrnAccessLog.Purpose.HR_CARD_PRINT),
                eq(RrnAccessLog.Result.NOT_FOUND), any());
        verify(store).insertLogs(eq(A), anyString(), eq(List.of(1L, 2L)), eq("MERGED"), eq(true), eq("u1"), any(), any());
    }

    @Test
    void 기본은_마스킹_값을_넣고_원문_조회_로그는_남기지_않으며_출력_기록을_남긴다() {
        emp(5L, "E005");
        when(documents.renderUnstored(any(), any(), any(), any(), any())).thenReturn(new byte[] {1});

        HrCardService.Output out = service.printOne(PERSONAL_VIEWER, 5L, false);

        assertThat(out.contentType()).isEqualTo("application/pdf");
        assertThat(out.fileName()).startsWith("hr-card-E005-");
        Map<String, Object> d = renderedDocs().get(0);
        assertThat(d.get("employee.rrn")).isEqualTo("900101-1******");
        assertThat(d.get("employee.empNo")).isEqualTo("E005");
        verify(keys, never()).open(any());
        verify(accessLogger, never()).log(any(), any(), anyLong(), any(), any(), any());
        verify(store).insertLogs(eq(A), anyString(), eq(List.of(5L)), eq("SINGLE"), eq(false), eq("u1"), eq(NOW),
                eq("127.0.0.1"));
    }

    @Test
    void 원문은_인사담당자만_넣고_사원마다_HR_CARD_PRINT_조회_로그를_남긴다() {
        emp(5L, "E005");
        when(documents.renderUnstored(any(), any(), any(), any(), any())).thenReturn(new byte[] {1});

        service.printOne(HR, 5L, true);

        assertThat(renderedDocs().get(0).get("employee.rrn")).isEqualTo("900101-1000000");
        verify(accessLogger).log(eq(A), any(), eq(5L), eq(RrnAccessLog.Purpose.HR_CARD_PRINT),
                eq(RrnAccessLog.Result.SUCCESS), any());
        verify(store).insertLogs(eq(A), anyString(), eq(List.of(5L)), eq("SINGLE"), eq(true), eq("u1"), any(),
                any());
    }

    @Test
    void 권한_없는_원문_요청은_403이고_거부_로그만_남기며_PDF와_출력_기록은_없다() {
        emp(5L, "E005");

        assertThatThrownBy(() -> service.printOne(VIEWER, 5L, true))
                .isInstanceOfSatisfying(EmployeeException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(accessLogger).log(eq(A), any(), eq(5L), eq(RrnAccessLog.Purpose.HR_CARD_PRINT),
                eq(RrnAccessLog.Result.DENIED), any());
        verify(documents, never()).renderUnstored(any(), any(), any(), any(), any());
        verify(store, never()).insertLogs(any(), any(), any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void 주민등록번호가_없으면_미등록으로_적는다() {
        emp(5L, "E005");
        when(rrnRows.findByEnterCdAndEmpId(A, 5L)).thenReturn(Optional.empty());
        when(documents.renderUnstored(any(), any(), any(), any(), any())).thenReturn(new byte[] {1});

        service.printOne(PERSONAL_VIEWER, 5L, false);

        assertThat(renderedDocs().get(0).get("employee.rrn")).isEqualTo(HrCardService.RRN_NONE);
    }

    @Test
    void 다른_법인_사원은_404이고_기록을_남기지_않는다() {
        when(employees.findByEnterCdAndEmpId(A, 9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.printOne(HR, 9L, false))
                .isInstanceOfSatisfying(HrCardException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).insertLogs(any(), any(), any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void 여러_명_ZIP_은_사원마다_PDF_하나와_사원마다_출력_기록() throws Exception {
        Employee e1 = emp(1L, "E001");
        Employee e2 = emp(2L, "E002");
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(A, 7L)).thenReturn(List.of(e1, e2));
        when(documents.renderUnstored(any(), any(), any(), any(), any())).thenReturn(new byte[] {1, 2});

        HrCardService.Output out = service.printBatch(HR, new HrCardService.BatchTarget(null, 7L, false),
                HrCardService.OutputKind.ZIP, false);

        assertThat(out.contentType()).isEqualTo("application/zip");
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.bytes()))) {
            for (ZipEntry z = zip.getNextEntry(); z != null; z = zip.getNextEntry()) {
                names.add(z.getName());
            }
        }
        assertThat(names).containsExactly("hr-card-E001.pdf", "hr-card-E002.pdf");
        verify(documents, times(2)).renderUnstored(eq(A), eq(DocKind.HR_CARD), any(), anyString(), eq("u1"));
        verify(store).insertLogs(eq(A), anyString(), eq(List.of(1L, 2L)), eq("ZIP"), eq(false), eq("u1"), any(),
                any());
    }

    @Test
    void 여러_명_한_PDF_는_사원_번호_순으로_한_번에_그린다() {
        Employee e1 = emp(1L, "E001");
        Employee e2 = emp(2L, "E002");
        when(employees.findByEnterCdAndEmpIdIn(eq(A), any())).thenReturn(List.of(e2, e1));
        when(documents.renderUnstored(any(), any(), any(), any(), any())).thenReturn(new byte[] {1});

        HrCardService.Output out = service.printBatch(HR, new HrCardService.BatchTarget(List.of(2L, 1L), null, false),
                HrCardService.OutputKind.MERGED, false);

        assertThat(out.empIds()).containsExactly(1L, 2L);
        assertThat(renderedDocs()).extracting(d -> d.get("employee.empNo")).containsExactly("E001", "E002");
    }

    @Test
    void 목록에_다른_법인_사원이_섞이면_404_한_명_형식은_400() {
        Employee e1 = emp(1L, "E001");
        when(employees.findByEnterCdAndEmpIdIn(eq(A), any())).thenReturn(List.of(e1));

        assertThatThrownBy(() -> service.printBatch(HR, new HrCardService.BatchTarget(List.of(1L, 99L), null, false),
                HrCardService.OutputKind.MERGED, false))
                .isInstanceOfSatisfying(HrCardException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.printBatch(HR, new HrCardService.BatchTarget(List.of(1L), null, false),
                HrCardService.OutputKind.SINGLE, false))
                .isInstanceOfSatisfying(HrCardException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(store, never()).insertLogs(any(), any(), any(), any(), anyBoolean(), any(), any(), any());
    }
}
