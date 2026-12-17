package com.glassehr.hrrecord;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.hrrecord.HrRecordDtos.EducationRequest;
import com.glassehr.hrrecord.HrRecordDtos.EducationView;
import com.glassehr.hrrecord.HrRecordDtos.FamilyRequest;
import com.glassehr.hrrecord.HrRecordDtos.FamilyView;
import com.glassehr.hrrecord.HrRecordDtos.LicenseRequest;
import com.glassehr.hrrecord.HrRecordDtos.LicenseView;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 가족·학력·자격 가져오기(#292)의 정상·오류 사례. 사번·이름은 모두 명백한 가짜 값이다.
 */
class HrRecordImportTargetTest {

    private static final RequestActor ACTOR = new RequestActor("hr1", RequestActor.Role.HR, "127.0.0.1", "C001");

    private static final String FAMILY_HEADER = header(FamilyImportTarget.COLUMNS);
    private static final String EDUCATION_HEADER = header(EducationImportTarget.COLUMNS);
    private static final String LICENSE_HEADER = header(LicenseImportTarget.COLUMNS);

    private HrRecordService service;
    private JdbcTemplate jdbc;
    private FamilyImportTarget family;
    private EducationImportTarget education;
    private LicenseImportTarget license;
    private DataImportService svc;

    @BeforeEach
    void setUp() {
        service = mock(HrRecordService.class);
        jdbc = mock(JdbcTemplate.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(anyString(), anyString()))
                .thenReturn(List.of());
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.FAMILY_RELATION))
                .thenAnswer(inv -> List.of(code("SPOUSE", "배우자"), code("CHILD", "자식")));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.SCHOOL_TYPE))
                .thenAnswer(inv -> List.of(code("UNIVERSITY", "대학교"), code("HIGH_SCHOOL", "고등학교")));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.GRADUATION_TYPE))
                .thenAnswer(inv -> List.of(code("GRADUATED", "졸업")));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.LICENSE_TYPE))
                .thenAnswer(inv -> List.of(code("NATIONAL_TECHNICAL", "국가기술자격")));
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(1L);
        when(e.getEmpNo()).thenReturn("X0001");
        when(employees.findByEnterCdAndEmpNo(anyString(), anyString())).thenReturn(Optional.empty());
        when(employees.findByEnterCdAndEmpNo("C001", "X0001")).thenReturn(Optional.of(e));
        var validator = Validation.buildDefaultValidatorFactory().getValidator();
        family = new FamilyImportTarget(service, employees, codes, validator, jdbc);
        education = new EducationImportTarget(service, employees, codes, validator, jdbc);
        license = new LicenseImportTarget(service, employees, codes, validator, jdbc);
        svc = new DataImportService(mock(ImportBatchStore.class));
    }

    private static CommonCode code(String code, String name) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.isActive()).thenReturn(true);
        return c;
    }

    private static String header(List<ImportColumn> columns) {
        return new String(ImportCsv.template(columns), StandardCharsets.UTF_8)
                .replace("﻿", "").lines().findFirst().orElseThrow();
    }

    private static byte[] csv(String header, String... rows) {
        return ("﻿" + header + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static String row(String... cells) {
        return String.join(",", cells);
    }

    // ── 가족 ──

    @Test
    void 가족_가져오기_정상_행은_코드와_이름_둘_다_받고_순서대로_등록한다() {
        // 결과 mock 은 when(...) 밖에서 먼저 만든다(안에서 만들면 Mockito UnfinishedStubbing).
        FamilyView first = mock(FamilyView.class);
        when(first.familyId()).thenReturn(11L);
        when(first.name()).thenReturn("가짜배우자");
        FamilyView second = mock(FamilyView.class);
        when(second.familyId()).thenReturn(12L);
        when(second.name()).thenReturn("가짜자식");
        when(service.createFamily(eq("C001"), eq(1L), any(), any())).thenReturn(first, second);
        byte[] f = csv(FAMILY_HEADER,
                row("X0001", "SPOUSE", "가짜배우자", "1990-01-02", "Y", "N", ""),
                row("X0001", "자식", "가짜자식", "1995-05-06", "N", "Y", "메모"));

        Preview p = svc.preview(family, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        Confirmed c = svc.confirm(family, "C001", f, "family.csv", ACTOR);
        assertThat(c.created()).isEqualTo(2);
        assertThat(c.labels()).containsExactly("X0001 가짜배우자", "X0001 가짜자식");
        verify(service).createFamily(eq("C001"), eq(1L),
                argThat((FamilyRequest r) -> "SPOUSE".equals(r.relationCode())
                        && "가짜배우자".equals(r.name()) && LocalDate.of(1990, 1, 2).equals(r.birthDate())
                        && Boolean.TRUE.equals(r.live()) && Boolean.FALSE.equals(r.support()) && r.note() == null),
                eq("hr1"));
        verify(service).createFamily(eq("C001"), eq(1L),
                argThat((FamilyRequest r) -> "CHILD".equals(r.relationCode())
                        && Boolean.FALSE.equals(r.live()) && Boolean.TRUE.equals(r.support())
                        && "메모".equals(r.note())),
                eq("hr1"));
    }

    @Test
    void 가족_행별_오류_사례() {
        Preview p = svc.preview(family, "C001", csv(FAMILY_HEADER,
                row("", "SPOUSE", "가짜배우자", "", "Y", "Y", ""),        // 사번 없음
                row("X0001", "SPOUSE", "가짜배우자", "", "Maybe", "Y", ""), // Y/N 아닌 동거
                row("X0001", "NOPE", "가짜배우자", "", "", "", ""),          // 없는 관계 코드
                row("X9999", "SPOUSE", "가짜배우자", "", "", "", ""),        // 없는 사번
                row("X0001", "SPOUSE", "가짜배우자", "1990-13-99", "", "", ""))); // 잘못된 생년월일
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(5);
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("사번을 써 주세요"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("Y 또는 N"));
        assertThat(p.rows().get(2).errors()).anyMatch(s -> s.contains("없는 가족 관계 코드예요: NOPE"));
        assertThat(p.rows().get(3).errors()).anyMatch(s -> s.contains("없는 사번이에요: X9999"));
        assertThat(p.rows().get(4).errors()).anyMatch(s -> s.contains("생년월일 날짜가 올바르지 않아요"));
    }

    // ── 학력 ──

    @Test
    void 학력_가져오기_정상_행은_연월을_그달_1일로_만든다() {
        EducationView first = mock(EducationView.class);
        when(first.educationId()).thenReturn(21L);
        when(first.schoolName()).thenReturn("가짜대학교");
        EducationView second = mock(EducationView.class);
        when(second.educationId()).thenReturn(22L);
        when(second.schoolName()).thenReturn("가짜고교");
        when(service.createEducation(eq("C001"), eq(1L), any(), any())).thenReturn(first, second);
        byte[] f = csv(EDUCATION_HEADER,
                row("X0001", "UNIVERSITY", "가짜대학교", "컴퓨터공학", "2015-03", "2019-02", "졸업", ""),
                row("X0001", "HIGH_SCHOOL", "가짜고교", "", "2010-03", "2013-02", "", ""));

        Preview p = svc.preview(education, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        Confirmed c = svc.confirm(education, "C001", f, "education.csv", ACTOR);
        assertThat(c.labels()).containsExactly("X0001 가짜대학교", "X0001 가짜고교");
        verify(service).createEducation(eq("C001"), eq(1L),
                argThat((EducationRequest r) -> "UNIVERSITY".equals(r.schoolTypeCode())
                        && LocalDate.of(2015, 3, 1).equals(r.enterYm())
                        && LocalDate.of(2019, 2, 1).equals(r.gradYm())
                        && "GRADUATED".equals(r.graduateTypeCode())),
                eq("hr1"));
        verify(service).createEducation(eq("C001"), eq(1L),
                argThat((EducationRequest r) -> "HIGH_SCHOOL".equals(r.schoolTypeCode()) && r.graduateTypeCode() == null),
                eq("hr1"));
    }

    @Test
    void 학력_행별_오류_사례() {
        Preview p = svc.preview(education, "C001", csv(EDUCATION_HEADER,
                row("X0001", "UNIVERSITY", "가짜대학교", "", "2015-13", "", "", ""),   // 달 범위 초과
                row("X0001", "UNIVERSITY", "가짜대학교", "", "2015년", "", "", ""),   // 형식 오류
                row("X0001", "NOPE", "가짜대학교", "", "2015-03", "", "", "")));      // 없는 학교 종류
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(3);
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("입학연월의 달이 올바르지 않아요: 2015-13"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("입학연월은(는) YYYY-MM 형식으로 써 주세요"));
        assertThat(p.rows().get(2).errors()).anyMatch(s -> s.contains("없는 학교 종류 코드예요: NOPE"));
    }

    @Test
    void 졸업_연월이_입학_연월보다_빠르면_그_행_오류다() {
        doThrow(HrRecordException.badRequest("졸업 연월은 입학 연월보다 빠를 수 없어요"))
                .when(service).checkEducation(eq("C001"), any());
        Preview p = svc.preview(education, "C001", csv(EDUCATION_HEADER,
                row("X0001", "UNIVERSITY", "가짜대학교", "", "2015-03", "2019-02", "", "")));
        assertThat(p.rows().get(0).errors()).containsExactly("졸업 연월은 입학 연월보다 빠를 수 없어요");
    }

    @Test
    void 긴_학교명과_자격명은_사번을_포함한_표시명만_100자로_줄인다() {
        String name = "가".repeat(93) + "🎓학교";
        String expected = "X0001 " + "가".repeat(93) + "🎓";
        EducationView school = mock(EducationView.class);
        when(school.schoolName()).thenReturn(name);
        when(service.createEducation(eq("C001"), eq(1L), any(), any())).thenReturn(school);
        LicenseView cert = mock(LicenseView.class);
        when(cert.licenseName()).thenReturn(name);
        when(service.createLicense(eq("C001"), eq(1L), any(), any())).thenReturn(cert);

        var edu = new EducationImportTarget.Item(1L, "X0001", mock(EducationRequest.class));
        var lic = new LicenseImportTarget.Item(1L, "X0001", mock(LicenseRequest.class));
        assertThat(education.apply("C001", edu, ACTOR).label()).isEqualTo(expected);
        assertThat(license.apply("C001", lic, ACTOR).label()).isEqualTo(expected);
    }

    // ── 자격 ──

    @Test
    void 자격_가져오기_정상_행은_만료일_없이도_등록된다() {
        LicenseView first = mock(LicenseView.class);
        when(first.licenseId()).thenReturn(31L);
        when(first.licenseName()).thenReturn("가짜기능장");
        LicenseView second = mock(LicenseView.class);
        when(second.licenseId()).thenReturn(32L);
        when(second.licenseName()).thenReturn("가짜면허증");
        when(service.createLicense(eq("C001"), eq(1L), any(), any())).thenReturn(first, second);
        byte[] f = csv(LICENSE_HEADER,
                row("X0001", "NATIONAL_TECHNICAL", "가짜기능장", "가짜발급처", "2020-05-01", "2027-05-01", "번호-1"),
                row("X0001", "국가기술자격", "가짜면허증", "", "", "", ""));

        Preview p = svc.preview(license, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        Confirmed c = svc.confirm(license, "C001", f, "license.csv", ACTOR);
        assertThat(c.labels()).containsExactly("X0001 가짜기능장", "X0001 가짜면허증");
        verify(service).createLicense(eq("C001"), eq(1L),
                argThat((LicenseRequest r) -> "NATIONAL_TECHNICAL".equals(r.licenseTypeCode())
                        && LocalDate.of(2020, 5, 1).equals(r.acquiredDate())
                        && LocalDate.of(2027, 5, 1).equals(r.expiryDate())
                        && "번호-1".equals(r.licenseNo())),
                eq("hr1"));
        verify(service).createLicense(eq("C001"), eq(1L),
                argThat((LicenseRequest r) -> r.expiryDate() == null && r.licenseNo() == null), eq("hr1"));
    }

    @Test
    void 자격_행별_오류_사례() {
        Preview p = svc.preview(license, "C001", csv(LICENSE_HEADER,
                row("X0001", "NOPE", "가짜자격", "", "", "", ""),             // 없는 자격 종류
                row("X0001", "NATIONAL_TECHNICAL", "가짜자격", "발급처", "2020-05-01", "2027-5-x", ""))); // 잘못된 만료일
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(2);
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("없는 자격 종류 코드예요: NOPE"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("만료일 날짜가 올바르지 않아요(YYYY-MM-DD)"));
    }

    @Test
    void 만료일이_취득일보다_빠르면_그_행_오류다() {
        doThrow(HrRecordException.badRequest("만료일은 취득일보다 빠를 수 없어요"))
                .when(service).checkLicense(eq("C001"), any());
        Preview p = svc.preview(license, "C001", csv(LICENSE_HEADER,
                row("X0001", "NATIONAL_TECHNICAL", "가짜자격", "", "2020-05-01", "2019-01-01", "")));
        assertThat(p.rows().get(0).errors()).containsExactly("만료일은 취득일보다 빠를 수 없어요");
    }

    // ── 되돌리기 ──

    @Test
    void 가져온_가족_기록은_되돌리면_지운다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_family"), eq(Long.class), eq("C001"), eq(11L)))
                .thenReturn(List.of(1L));
        family.undo("C001", 11L, "X0001 가짜배우자", ACTOR);
        verify(jdbc).update("DELETE FROM hr_family WHERE enter_cd = ? AND family_id = ?", "C001", 11L);
        verify(service).logImportUndo("C001", 1L, HrRecordChangeLog.Kind.FAMILY, 11L, "hr1", "X0001 가짜배우자");
    }

    @Test
    void 학력과_자격_되돌리기는_각_삭제_이력에_작업자를_남긴다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_education"), eq(Long.class), eq("C001"), eq(21L)))
                .thenReturn(List.of(2L));
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_license"), eq(Long.class), eq("C001"), eq(31L)))
                .thenReturn(List.of(3L));
        education.undo("C001", 21L, "가짜대학교", ACTOR);
        license.undo("C001", 31L, "가짜기능장", ACTOR);
        verify(service).logImportUndo("C001", 2L, HrRecordChangeLog.Kind.EDUCATION, 21L, "hr1", "가짜대학교");
        verify(service).logImportUndo("C001", 3L, HrRecordChangeLog.Kind.LICENSE, 31L, "hr1", "가짜기능장");
    }

    @Test
    void 가져온_학력_기록이_이미_없으면_되돌리지_않는다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_education"), eq(Long.class), eq("C001"), eq(21L)))
                .thenReturn(List.of());
        assertThatThrownBy(() -> education.undo("C001", 21L, "X0001 가짜대학교", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("이미 없어요");
                });
        verify(jdbc, never()).update(startsWith("DELETE"), any(Object[].class));
    }

    @Test
    void 가져온_뒤_자격_기록을_쓰는_데이터가_생겼으면_되돌리지_않는다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_license"), eq(Long.class), eq("C001"), eq(31L)))
                .thenReturn(List.of(1L));
        doThrow(new DataIntegrityViolationException("fk"))
                .when(jdbc).update(startsWith("DELETE FROM hr_license"), any(Object[].class));
        assertThatThrownBy(() -> license.undo("C001", 31L, "X0001 가짜기능장", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }
}