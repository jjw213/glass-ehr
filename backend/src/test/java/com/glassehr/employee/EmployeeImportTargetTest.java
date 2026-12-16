package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.NotConfirmableException;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.DataImportService.RowResult;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeDtos.EmployeeView;
import com.glassehr.org.OrgWriteLock;
import jakarta.validation.Validation;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 사원 일괄 등록(#20)을 데이터 가져오기 공통 부품(#206)으로 옮긴 대상의 미리보기·확정·되돌리기. 값은 모두 명백한 가짜 값이다.
 */
class EmployeeImportTargetTest {

    private static final String HEADER = new String(
            ImportCsv.template(EmployeeImportTarget.COLUMNS), StandardCharsets.UTF_8)
            .replace("﻿", "").lines().findFirst().orElseThrow();
    private static final RequestActor ACTOR = new RequestActor("hr1", RequestActor.Role.HR, "127.0.0.1", "C001");

    private EmployeeService employees;
    private RrnService rrns;
    private CommonCodeRepository codes;
    private OrgWriteLock orgLock;
    private JdbcTemplate jdbc;
    private EmployeeImportTarget target;
    private DataImportService svc;

    @BeforeEach
    void setUp() {
        employees = mock(EmployeeService.class);
        orgLock = mock(OrgWriteLock.class);
        rrns = mock(RrnService.class);
        codes = mock(CommonCodeRepository.class);
        jdbc = mock(JdbcTemplate.class);
        BizSiteRepository sites = mock(BizSiteRepository.class);
        BizSite site = mock(BizSite.class);
        when(site.isActive()).thenReturn(true);
        when(sites.findByEnterCdAndSiteCode("C001", "S01")).thenReturn(Optional.of(site));
        when(sites.findByEnterCdAndSiteCode("C001", "S99")).thenReturn(Optional.empty());
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(anyString(), anyString())).thenReturn(List.of());
        // 코드 mock 은 when(...) 밖에서 먼저 만든다(안에서 만들면 Mockito UnfinishedStubbing).
        List<CommonCode> types = List.of(code("REGULAR", "정규직", true), code("CONTRACT", "기간제", true));
        List<CommonCode> grades = List.of(code("STAFF", "사원", true), code("OLD1", "대리", false),
                code("ASSOC", "대리", true), code("X1", "중복", true), code("X2", "중복", true));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.EMPLOYMENT_TYPE))
                .thenReturn(types);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.JOB_GRADE))
                .thenReturn(grades);
        target = new EmployeeImportTarget(employees, rrns, sites, codes,
                Validation.buildDefaultValidatorFactory().getValidator(), orgLock, jdbc);
        svc = new DataImportService(mock(ImportBatchStore.class));
    }

    private static CommonCode code(String code, String name, boolean active) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.isActive()).thenReturn(active);
        return c;
    }

    /** 양식 열 순서대로 한 행. rrn 은 마지막 열. */
    private static String row(String site, String name, String gender, String birth, String hire, String type,
            String end, String dept, String rrn) {
        return row(site, name, gender, birth, hire, type, end, dept, "STAFF", rrn);
    }

    private static String row(String site, String name, String gender, String birth, String hire, String type,
            String end, String dept, String grade, String rrn) {
        // 사업장,성명,성별,생년월일,주소,이력,종사업무,직군,입사일,갱신일,계약시작,계약종료,고용형태,주소정,근무지,고용메모,기타,부서,직급,직책,주민
        return String.join(",", site, name, gender, birth, "\"가상시 예시구, 샘플로 1\"", "", "개발", "", hire, "",
                end.isEmpty() ? "" : hire, end, type, "2400", "", "", "", dept, grade, "", rrn);
    }

    private static byte[] file(String... rows) {
        return ("﻿" + HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private Preview preview(byte[] f) {
        return svc.preview(target, "C001", f);
    }

    private Confirmed confirm(byte[] f) {
        return svc.confirm(target, "C001", f, "employees.csv", ACTOR);
    }

    private static final String OK1 = row("S01", "예시사원일", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "10",
            "000000-0000001");
    private static final String OK2 = row("S01", "예시사원이", "M", "1998/2/3", "2026.3.2", "REGULAR", "", "", "");

    @Test
    void 양식은_필수_표시_머리글과_설명_예시_행이_있고_설명_예시_행은_등록되지_않는다() {
        byte[] t = svc.template(target);
        String s = new String(t, StandardCharsets.UTF_8);
        assertThat(s).startsWith("﻿사업장코드*,성명*,성별(M/F)*,생년월일*,주소*,이력,");
        List<String> lines = s.strip().lines().toList();
        assertThat(lines).hasSize(3);
        assertThat(lines.get(1)).startsWith("#설명) 필수. 사업장 코드,필수,필수. M 또는 F,");
        assertThat(lines.get(2)).startsWith("#예시) S01,예시사원,F,1990-01-01,");
        // 양식을 그대로 올리면 설명·예시 행은 건너뛰어 등록할 행이 없다
        assertThat(preview(t).fileErrors()).containsExactly("등록할 행이 없어요");
        // 예시 행을 남긴 채 한 행을 채워 올리면 그 행만 읽는다
        Preview p = preview((s + OK2 + "\r\n").getBytes(StandardCharsets.UTF_8));
        assertThat(p.totalRows()).isEqualTo(1);
        assertThat(p.rows().get(0).rowNo()).isEqualTo(4);
    }

    @Test
    void 오류가_없으면_확정_가능이고_저장하지_않는다() {
        Preview p = preview(file(OK1, OK2));
        assertThat(p.fileErrors()).isEmpty();
        assertThat(p.totalRows()).isEqualTo(2);
        assertThat(p.errorRows()).isZero();
        assertThat(p.confirmable()).isTrue();
        assertThat(p.shownColumns()).containsExactly("사업장코드", "성명", "입사일");
        assertThat(p.rows()).extracting(RowResult::rowNo).containsExactly(2, 3);
        assertThat(p.rows().get(1).values()).containsEntry("성명", "예시사원이").containsEntry("입사일", "2026.3.2");
        verify(employees, times(2)).checkCreate(any(), any());
        verify(employees, never()).create(any(), any(), any());
    }

    @Test
    void 행마다_오류를_보이고_보이지_않는_열의_값은_되돌려주지_않는다() {
        when(rrns.isRegistered("C001", Rrn.parse("000000-0000009"))).thenReturn(true);
        doThrow(EmployeeException.badRequest("근로계약 종료일을 확인해 주세요")).when(employees)
                .checkCreate(eq("C001"), org.mockito.ArgumentMatchers.argThat(r -> r != null && "예시사원칠".equals(r.name())));
        Preview p = preview(file(
                OK1,
                row("S01", "", "X", "1999-02-30", "2026-03-02", "REGULAR", "", "abc", "12345-6789012"),
                row("S99", "예시사원삼", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "", ""),
                row("S01", "예시사원사", "F", "1999-01-01", "2026-03-02", "NOPE", "", "", ""),
                row("S01", "예시사원오", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "", "000000-0000001"),
                row("S01", "예시사원육", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "", "000000-0000009"),
                row("S01", "예시사원칠", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "", "")));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(6);
        List<List<String>> errs = p.rows().stream().map(RowResult::errors).toList();
        assertThat(errs.get(0)).isEmpty();
        assertThat(errs.get(1)).contains("생년월일 날짜가 올바르지 않아요(YYYY-MM-DD)", "부서ID은(는) 숫자로 써 주세요",
                "주민등록번호 형식이 올바르지 않아요(숫자 6자리-숫자 7자리)", "성명을 입력해 주세요", "성별은 M 또는 F예요");
        assertThat(errs.get(2)).containsExactly("사업장이 없어요: S99");
        assertThat(errs.get(3)).containsExactly("없는 고용형태 코드예요: NOPE");
        assertThat(errs.get(4)).containsExactly("주민등록번호가 2행과 같아요");
        assertThat(errs.get(5)).containsExactly("이미 다른 사원에게 등록된 주민등록번호예요");
        assertThat(errs.get(6)).containsExactly("근로계약 종료일을 확인해 주세요");
        assertThat(p.toString()).doesNotContain("0000001").doesNotContain("6789012").doesNotContain("가상시")
                .doesNotContain("1999");
    }

    @Test
    void 공통코드는_코드나_이름으로_받고_없는_값은_만들지_않고_오류() {
        Preview p = preview(file(
                row("S01", "예시사원일", "F", "1999-01-01", "2026-03-02", "정규직", "", "", "대리", ""),
                row("S01", "예시사원이", "F", "1999-01-01", "2026-03-02", "regular", "", "", "staff", ""),
                row("S01", "예시사원삼", "F", "1999-01-01", "2026-03-02", "계약직", "", "", "STAFF", ""),
                row("S01", "예시사원사", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "", "중복", "")));
        assertThat(p.rows().get(0).errors()).isEmpty();
        assertThat(p.rows().get(1).errors()).isEmpty();
        assertThat(p.rows().get(2).errors()).containsExactly("없는 고용형태 코드예요: 계약직");
        assertThat(p.rows().get(3).errors()).containsExactly("이름이 같은 직급 코드가 여러 개예요. 코드로 써 주세요: 중복");
        ArgumentCaptor<EmployeeCreateRequest> req = ArgumentCaptor.forClass(EmployeeCreateRequest.class);
        verify(employees, times(2)).checkCreate(eq("C001"), req.capture());
        // 이름 '대리'는 사용 중인 ASSOC 하나로, 소문자 코드는 대문자 코드로 바꾼다
        assertThat(req.getAllValues().get(0).employmentTypeCode()).isEqualTo("REGULAR");
        assertThat(req.getAllValues().get(0).jobGradeCode()).isEqualTo("ASSOC");
        assertThat(req.getAllValues().get(1).jobGradeCode()).isEqualTo("STAFF");
        verify(codes, never()).save(any());
    }

    @Test
    void 머리글이_틀리면_파일_오류() {
        Preview p = preview("성명,모르는열\r\n예시,1\r\n".getBytes(StandardCharsets.UTF_8));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.fileErrors()).contains("모르는 열이에요: 모르는열", "필수 열이 없어요: 사업장코드", "필수 열이 없어요: 입사일");
        assertThat(preview(new byte[0]).fileErrors()).containsExactly("파일이 비어 있어요");
        assertThat(preview(file()).fileErrors()).containsExactly("등록할 행이 없어요");
    }

    @Test
    void 행_수_상한을_넘으면_거부() {
        String[] rows = new String[DataImportService.MAX_ROWS + 1];
        java.util.Arrays.fill(rows, OK2);
        Preview p = preview(file(rows));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.fileErrors()).hasSize(1);
        assertThat(p.fileErrors().get(0)).contains("1000행까지");
    }

    @Test
    void 열_순서가_달라도_되고_빈_줄은_건너뛴다() {
        String csv = "입사일*,성명*,사업장코드,성별(M/F),생년월일,주소,종사업무,고용형태코드\n"
                + "2026-03-02,예시사원일,S01,F,1999-01-01,가상시,개발,REGULAR\n\n,,,,,,,\n";
        Preview p = preview(csv.getBytes(StandardCharsets.UTF_8));
        assertThat(p.fileErrors()).isEmpty();
        assertThat(p.totalRows()).isEqualTo(1);
        assertThat(p.confirmable()).isTrue();
    }

    @Test
    void 머리글이_없는_칸에_값이_있으면_버리지_않고_행_오류로_알린다() {
        Preview p = preview(file(OK2 + ",나머지 메모", OK2 + ",,", OK1));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(1);
        assertThat(p.rows().get(0).errors())
                .containsExactly("22번째 칸에 값이 있지만 머리글이 없어요. 쉼표가 들어간 값은 따옴표로 감싸 주세요");
        assertThat(p.rows().get(1).errors()).isEmpty();
        assertThat(p.toString()).doesNotContain("나머지 메모");

        String csv = "입사일*,성명*,,사업장코드,성별(M/F),생년월일,주소,종사업무,고용형태코드\n"
                + "2026-03-02,예시사원일,숨은값,S01,F,1999-01-01,가상시,개발,REGULAR\n";
        Preview q = preview(csv.getBytes(StandardCharsets.UTF_8));
        assertThat(q.rows().get(0).errors()).containsExactly(
                "3번째 칸에 값이 있지만 머리글이 없어요. 쉼표가 들어간 값은 따옴표로 감싸 주세요");
    }

    @Test
    void 한글_윈도우_엑셀의_MS949_CSV도_읽는다() {
        String csv = HEADER + "\r\n" + OK2 + "\r\n";
        Preview p = preview(csv.getBytes(Charset.forName("MS949")));
        assertThat(p.fileErrors()).isEmpty();
        assertThat(p.rows().get(0).values()).containsEntry("성명", "예시사원이");
    }

    @Test
    void 확정은_오류가_있으면_아무것도_저장하지_않는다() {
        byte[] f = file(OK1, row("S99", "예시사원삼", "F", "1999-01-01", "2026-03-02", "REGULAR", "", "", ""));
        assertThatThrownBy(() -> confirm(f))
                .isInstanceOfSatisfying(NotConfirmableException.class, e -> {
                    assertThat(e.preview().errorRows()).isEqualTo(1);
                    assertThat(e.preview().rows().get(1).errors()).containsExactly("사업장이 없어요: S99");
                });
        verify(employees, never()).create(any(), any(), any());
    }

    @Test
    void 확정은_오류가_없으면_파일_순서대로_모두_등록한다() {
        when(employees.create(any(), any(), any())).thenReturn(view(11, "S01-2026-001"), view(12, "S01-2026-002"));
        Confirmed c = confirm(file(OK1, OK2));
        assertThat(c.created()).isEqualTo(2);
        assertThat(c.labels()).containsExactly("S01-2026-001", "S01-2026-002");
        ArgumentCaptor<EmployeeCreateRequest> req = ArgumentCaptor.forClass(EmployeeCreateRequest.class);
        verify(employees, times(2)).create(eq("C001"), req.capture(), any());
        EmployeeCreateRequest first = req.getAllValues().get(0);
        assertThat(first.address()).isEqualTo("가상시 예시구, 샘플로 1");
        assertThat(first.deptId()).isEqualTo(10L);
        assertThat(first.weeklyContractMinutes()).isEqualTo(2400);
        assertThat(first.rrn()).isEqualTo(Rrn.parse("000000-0000001"));
        assertThat(req.getAllValues().get(1).birthDate()).isEqualTo(LocalDate.of(1998, 2, 3));
    }

    @Test
    void 확정은_부서를_읽는_검사보다_먼저_조직_쓰기_잠금을_잡는다() {
        when(employees.create(any(), any(), any())).thenReturn(view(11, "S01-2026-001"), view(12, "S01-2026-002"));
        confirm(file(OK1, OK2));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(orgLock, employees);
        order.verify(orgLock).acquire();
        order.verify(employees, times(2)).checkCreate(any(), any());
    }

    @Test
    void 미리보기는_조직_쓰기_잠금을_잡지_않는다() {
        preview(file(OK1, OK2));
        verify(orgLock, never()).acquire();
    }

    @Test
    void 확정_중_한_행이라도_실패하면_행_번호와_함께_예외를_던져_트랜잭션을_되돌린다() {
        when(employees.create(any(), any(), any())).thenReturn(view(11, "S01-2026-001"))
                .thenThrow(EmployeeException.conflict("다른 변경과 충돌"));
        assertThatThrownBy(() -> confirm(file(OK1, OK2)))
                .isInstanceOfSatisfying(DataImportException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).startsWith("3행: ").contains("등록하지 않았어요");
                });
    }

    @Test
    void 닫히지_않은_따옴표는_뒤_행을_삼키지_않고_파일_오류로_거부한다() {
        String broken = OK1.replace(",개발,", ",\"개발,");
        Preview p = preview(file(broken, OK2));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.fileErrors()).containsExactly("따옴표(\")로 시작한 칸이 닫히지 않았어요. 파일 형식을 확인해 주세요");
        assertThat(p.rows()).isEmpty();
        assertThatThrownBy(() -> confirm(file(broken, OK2))).isInstanceOf(NotConfirmableException.class);
        verify(employees, never()).create(any(), any(), any());
    }

    @Test
    void 되돌리기는_입사_등록이_만든_행만_지우고_다른_데이터가_생겼으면_409() {
        when(jdbc.queryForList(anyString(), eq(Integer.class), eq("C001"), anyLong())).thenReturn(List.of(0));
        when(jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", "C001", 11L)).thenReturn(1);
        target.undo("C001", 11L, "S01-2026-001", ACTOR);
        verify(jdbc).update("DELETE FROM emp_rrn WHERE enter_cd = ? AND emp_id = ?", "C001", 11L);

        when(jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", "C001", 12L))
                .thenThrow(new DataIntegrityViolationException("fk"));
        assertThatThrownBy(() -> target.undo("C001", 12L, "S01-2026-002", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));

        when(jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", "C001", 13L)).thenReturn(0);
        assertThatThrownBy(() -> target.undo("C001", 13L, "S01-2026-003", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 보존기한이_남은_퇴직_사원이면_행을_잠근_뒤_되돌리기를_거부한다() {
        when(jdbc.queryForList(anyString(), eq(Integer.class), eq("C001"), eq(11L))).thenReturn(List.of(1));

        assertThatThrownBy(() -> target.undo("C001", 11L, "S01-2026-001", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("보존기한이 남은 퇴직 사원");
                });
        verify(jdbc).queryForList(org.mockito.ArgumentMatchers.contains("FOR UPDATE"), eq(Integer.class),
                eq("C001"), eq(11L));
        verify(jdbc, never()).update(eq("DELETE FROM emp_rrn WHERE enter_cd = ? AND emp_id = ?"), any(), any());
        verify(jdbc, never()).update(eq("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?"), any(), any());
    }

    private static EmployeeView view(long empId, String empNo) {
        return new EmployeeView(empId, empNo, "S01", "예시사원", "F", LocalDate.of(1999, 1, 1), "가상시", null, "개발", null,
                LocalDate.of(2026, 3, 2), null, null, null, "REGULAR", 2400, null, null, 10L, "STAFF", null, null, null,
                null, null, null, null);
    }
}
