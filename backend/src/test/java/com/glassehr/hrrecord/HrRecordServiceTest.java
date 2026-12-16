package com.glassehr.hrrecord;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeId;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.hrrecord.HrRecordDtos.ChangeView;
import com.glassehr.hrrecord.HrRecordDtos.EducationRequest;
import com.glassehr.hrrecord.HrRecordDtos.ExpiringLicenseView;
import com.glassehr.hrrecord.HrRecordDtos.FamilyRequest;
import com.glassehr.hrrecord.HrRecordDtos.FamilyView;
import com.glassehr.hrrecord.HrRecordDtos.LicenseRequest;
import com.glassehr.hrrecord.HrRecordDtos.LicenseView;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 가족·학력·자격 등록·수정·삭제와 변경 이력, 만료 앞 자격 목록 (#292).
 * 저장소는 메모리 가짜. 코드는 코드 이름이 "{코드} 이름" 인 가짜를 쓴다.
 */
class HrRecordServiceTest {

    private final Map<Long, HrFamily> familyStore = new HashMap<>();
    private final Map<Long, HrEducation> educationStore = new HashMap<>();
    private final Map<Long, HrLicense> licenseStore = new HashMap<>();
    private final Map<Long, HrRecordChangeLog> logStore = new HashMap<>();
    private final Map<Long, Employee> emps = new HashMap<>();
    private final Map<CommonCodeId, CommonCode> codeStore = new HashMap<>();
    private long nextFamilyId = 1;
    private long nextEducationId = 1;
    private long nextLicenseId = 1;
    private long nextLogId = 1;

    private HrRecordService service;

    private Employee emp(long id) {
        Employee e = mock(Employee.class);
        when(e.getEnterCd()).thenReturn("C001");
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn("S01-2024-00" + id);
        when(e.getName()).thenReturn("예시사원" + id);
        emps.put(id, e);
        return e;
    }

    private void code(String group, String code, boolean active) {
        CommonCode c = mock(CommonCode.class);
        when(c.isActive()).thenReturn(active);
        when(c.getGroupCode()).thenReturn(group);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(code + " 이름");
        codeStore.put(new CommonCodeId("C001", group, code), c);
    }

    private List<HrRecordChangeLog> logs() {
        List<HrRecordChangeLog> all = new ArrayList<>(logStore.values());
        all.sort(Comparator.comparing(HrRecordChangeLog::getLogId));
        return all;
    }

    @BeforeEach
    void setUp() {
        HrFamilyRepository families = mock(HrFamilyRepository.class);
        when(families.findByEnterCdAndEmpIdOrderByFamilyIdAsc(any(), anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(1);
            return familyStore.values().stream()
                    .filter(f -> f.getEmpId() == id)
                    .sorted(Comparator.comparing(HrFamily::getFamilyId)).toList();
        });
        when(families.findByEnterCdAndFamilyId(any(), anyLong())).thenAnswer(inv -> Optional.ofNullable(
                familyStore.get(inv.<Long>getArgument(1))).filter(f -> f.getEnterCd().equals(inv.<String>getArgument(0))));
        when(families.saveAndFlush(any())).thenAnswer(inv -> {
            HrFamily f = inv.getArgument(0);
            if (f.getFamilyId() == null) {
                ReflectionTestUtils.setField(f, "familyId", nextFamilyId++);
            }
            familyStore.put(f.getFamilyId(), f);
            return f;
        });
        doAnswer(inv -> {
            familyStore.remove(((HrFamily) inv.getArgument(0)).getFamilyId());
            return null;
        }).when(families).delete(any());

        HrEducationRepository educations = mock(HrEducationRepository.class);
        when(educations.findByEnterCdAndEmpIdOrderByEnterYmAscEducationIdAsc(any(), anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(1);
            return educationStore.values().stream()
                    .filter(e -> e.getEmpId() == id)
                    .sorted(Comparator.comparing(HrEducation::getEnterYm, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(HrEducation::getEducationId))
                    .toList();
        });
        when(educations.findByEnterCdAndEducationId(any(), anyLong())).thenAnswer(inv -> Optional.ofNullable(
                educationStore.get(inv.<Long>getArgument(1))).filter(e -> e.getEnterCd().equals(inv.<String>getArgument(0))));
        when(educations.saveAndFlush(any())).thenAnswer(inv -> {
            HrEducation e = inv.getArgument(0);
            if (e.getEducationId() == null) {
                ReflectionTestUtils.setField(e, "educationId", nextEducationId++);
            }
            educationStore.put(e.getEducationId(), e);
            return e;
        });
        doAnswer(inv -> {
            educationStore.remove(((HrEducation) inv.getArgument(0)).getEducationId());
            return null;
        }).when(educations).delete(any());

        HrLicenseRepository licenses = mock(HrLicenseRepository.class);
        when(licenses.findByEnterCdAndEmpIdOrderByExpiryDateAscLicenseIdAsc(any(), anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(1);
            return licenseStore.values().stream()
                    .filter(l -> l.getEmpId() == id)
                    .sorted(Comparator.comparing(HrLicense::getExpiryDate, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(HrLicense::getLicenseId))
                    .toList();
        });
        when(licenses.findByEnterCdAndExpiryDateLessThanEqualOrderByExpiryDateAscLicenseIdAsc(any(), any())).thenAnswer(inv -> {
            LocalDate limit = inv.getArgument(1);
            return licenseStore.values().stream()
                    .filter(l -> l.getExpiryDate() != null && !l.getExpiryDate().isAfter(limit))
                    .sorted(Comparator.comparing(HrLicense::getExpiryDate).thenComparing(HrLicense::getLicenseId))
                    .toList();
        });
        when(licenses.findByEnterCdAndLicenseId(any(), anyLong())).thenAnswer(inv -> Optional.ofNullable(
                licenseStore.get(inv.<Long>getArgument(1))).filter(l -> l.getEnterCd().equals(inv.<String>getArgument(0))));
        when(licenses.saveAndFlush(any())).thenAnswer(inv -> {
            HrLicense l = inv.getArgument(0);
            if (l.getLicenseId() == null) {
                ReflectionTestUtils.setField(l, "licenseId", nextLicenseId++);
            }
            licenseStore.put(l.getLicenseId(), l);
            return l;
        });
        doAnswer(inv -> {
            licenseStore.remove(((HrLicense) inv.getArgument(0)).getLicenseId());
            return null;
        }).when(licenses).delete(any());

        HrRecordChangeLogRepository changeLogs = mock(HrRecordChangeLogRepository.class);
        when(changeLogs.findByEnterCdAndEmpIdOrderByLogIdDesc(any(), anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(1);
            return logs().stream().filter(l -> l.getEmpId() == id)
                    .sorted(Comparator.comparing(HrRecordChangeLog::getLogId).reversed()).toList();
        });
        when(changeLogs.saveAndFlush(any())).thenAnswer(inv -> {
            HrRecordChangeLog l = inv.getArgument(0);
            if (l.getLogId() == null) {
                ReflectionTestUtils.setField(l, "logId", nextLogId++);
            }
            logStore.put(l.getLogId(), l);
            return l;
        });

        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(employees.findByEnterCdAndEmpId(any(), anyLong())).thenAnswer(inv ->
                Optional.ofNullable(emps.get(inv.<Long>getArgument(1))));
        when(employees.findByEnterCdAndEmpIdIn(any(), any())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(1);
            return ids.stream().map(emps::get).filter(e -> e != null).toList();
        });

        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeAndCode(any(), any(), any())).thenAnswer(inv -> Optional.ofNullable(codeStore.get(
                new CommonCodeId(inv.<String>getArgument(0), inv.<String>getArgument(1), inv.<String>getArgument(2)))));
        code(CodeGroups.FAMILY_RELATION, "SPOUSE", true);
        code(CodeGroups.FAMILY_RELATION, "CHILD", true);
        code(CodeGroups.FAMILY_RELATION, "OLD_REL", false);
        code(CodeGroups.SCHOOL_TYPE, "UNIVERSITY", true);
        code(CodeGroups.SCHOOL_TYPE, "HIGH_SCHOOL", true);
        code(CodeGroups.GRADUATION_TYPE, "GRADUATED", true);
        code(CodeGroups.LICENSE_TYPE, "NATIONAL_TECHNICAL", true);

        emp(1);
        emp(2);
        service = new HrRecordService(families, educations, licenses, changeLogs, employees, codes,
                Clock.fixed(Instant.parse("2026-11-12T01:00:00Z"), ZoneId.of("Asia/Seoul")));
    }

    private static FamilyRequest family(String relation, String name, boolean live, boolean support) {
        return new FamilyRequest(relation, name, LocalDate.of(1990, 1, 2), live, support, null);
    }

    private static EducationRequest education(String type, String name, LocalDate enter, LocalDate grad, String gradType) {
        return new EducationRequest(type, name, "컴퓨터공학", enter, grad, gradType, null);
    }

    private static LicenseRequest license(String type, String name, LocalDate acquired, LocalDate expiry) {
        return new LicenseRequest(type, name, "발급기관", acquired, expiry, "번호-1");
    }

    private static int status(Runnable r) {
        try {
            r.run();
        } catch (HrRecordException e) {
            return e.status().value();
        }
        return 200;
    }

    // ── 가족 ──

    @Test
    void 가족을_등록하고_변경_이력이_남는다() {
        FamilyView v = service.createFamily("C001", 1, family("SPOUSE", "  배우자  ", true, false), "hr1");
        assertThat(v.familyId()).isEqualTo(1);
        assertThat(v.relationName()).isEqualTo("SPOUSE 이름");
        assertThat(v.name()).isEqualTo("배우자"); // 앞뒤 공백을 자른다
        assertThat(v.live()).isTrue();
        assertThat(v.support()).isFalse();

        HrRecordChangeLog log = logs().get(0);
        assertThat(log.getRecordKind()).isEqualTo(HrRecordChangeLog.Kind.FAMILY);
        assertThat(log.getChangeKind()).isEqualTo(HrRecordChangeLog.Change.CREATE);
        assertThat(log.getChangedBy()).isEqualTo("hr1");
        assertThat(log.getDetail()).isEqualTo("추가: SPOUSE 배우자");
        assertThat(log.getRecordId()).isEqualTo(1L);
    }

    @Test
    void 가족_목록은_등록_순서로_코드_이름을_함께_준다() {
        service.createFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr1");
        service.createFamily("C001", 1, family("CHILD", "자식", false, true), "hr1");
        List<FamilyView> views = service.listFamily("C001", 1);
        assertThat(views).extracting(FamilyView::relationName).containsExactly("SPOUSE 이름", "CHILD 이름");
        assertThat(views).extracting(FamilyView::familyId).containsExactly(1L, 2L);
    }

    @Test
    void 가족을_수정하면_달라진_필드만_이력에_남긴다() {
        service.createFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr1");
        FamilyView v = service.updateFamily("C001", 1,
                new FamilyRequest("CHILD", "배우자", LocalDate.of(1990, 1, 2), false, false, "메모"), "hr2");
        assertThat(v.relationCode()).isEqualTo("CHILD");
        assertThat(logs().get(1).getDetail())
                .isEqualTo("수정: 관계: SPOUSE→CHILD, 동거: Y→N, 메모: null→메모");
    }

    @Test
    void 바꾸지_않으면_변경_없음으로_남긴다() {
        service.createFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr1");
        service.updateFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr2");
        assertThat(logs().get(1).getDetail()).isEqualTo("수정: 변경 없음");
    }

    @Test
    void 가족을_삭제하면_이력에_남기고_없앤다() {
        service.createFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr1");
        service.deleteFamily("C001", 1, "hr2");
        assertThat(familyStore).isEmpty();
        assertThat(logs().get(1).getDetail()).isEqualTo("삭제: SPOUSE 배우자");
        assertThat(logs().get(1).getChangeKind()).isEqualTo(HrRecordChangeLog.Change.DELETE);
        assertThat(status(() -> service.deleteFamily("C001", 1, "hr2"))).isEqualTo(404);
    }

    @Test
    void 다른_법인이_만든_사원과_기록은_404() {
        // emps 에 없는(=다른 법인) 사번
        assertThat(status(() -> service.createFamily("C001", 99, family("SPOUSE", "배우자", true, false), "hr1")))
                .isEqualTo(404);
        service.createFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr1");
        // 다른 법인 코드로 부르면 저장소에 없다
        assertThat(status(() -> service.updateFamily("C999", 1, family("CHILD", "배우자", true, false), "hr1")))
                .isEqualTo(404);
    }

    @Test
    void 없는_거나_사용_중이지_않은_관계_코드는_400() {
        assertThat(status(() -> service.createFamily("C001", 1, family("NOPE", "배우자", true, false), "hr1")))
                .isEqualTo(400);
        assertThat(status(() -> service.createFamily("C001", 1, family("OLD_REL", "배우자", true, false), "hr1")))
                .isEqualTo(400);
        assertThat(familyStore).isEmpty();
        assertThat(logStore).isEmpty();
    }

    @Test
    void 비활성_코드도_기존_기록에는_이름을_보이고_새_입력은_거부한다() {
        var family = family("CHILD", "예시", true, false);
        var education = education("UNIVERSITY", "예시대", null, null, "GRADUATED");
        var license = license("NATIONAL_TECHNICAL", "예시자격", null, LocalDate.of(2026, 12, 1));
        service.createFamily("C001", 1, family, "hr1");
        service.createEducation("C001", 1, education, "hr1");
        service.createLicense("C001", 1, license, "hr1");

        code(CodeGroups.FAMILY_RELATION, "CHILD", false);
        code(CodeGroups.SCHOOL_TYPE, "UNIVERSITY", false);
        code(CodeGroups.GRADUATION_TYPE, "GRADUATED", false);
        code(CodeGroups.LICENSE_TYPE, "NATIONAL_TECHNICAL", false);

        assertThat(service.listFamily("C001", 1).get(0).relationName()).isEqualTo("CHILD 이름");
        var school = service.listEducation("C001", 1).get(0);
        assertThat(school.schoolTypeName()).isEqualTo("UNIVERSITY 이름");
        assertThat(school.graduateTypeName()).isEqualTo("GRADUATED 이름");
        assertThat(service.listLicense("C001", 1).get(0).licenseTypeName()).isEqualTo("NATIONAL_TECHNICAL 이름");
        assertThat(service.expiringLicenses("C001", LocalDate.of(2026, 11, 12), 30).get(0).licenseTypeName())
                .isEqualTo("NATIONAL_TECHNICAL 이름");

        assertThat(status(() -> service.createFamily("C001", 1, family, "hr1"))).isEqualTo(400);
        assertThat(status(() -> service.createEducation("C001", 1, education, "hr1"))).isEqualTo(400);
        assertThat(status(() -> service.createLicense("C001", 1, license, "hr1"))).isEqualTo(400);
    }

    // ── 학력 ──

    @Test
    void 학력을_등록하면_연월은_그달_1일로_맞추고_이력이_남는다() {
        var v = service.createEducation("C001", 1,
                education("UNIVERSITY", "예시대학교", LocalDate.of(2015, 3, 15), LocalDate.of(2019, 2, 28),
                        "GRADUATED"),
                "hr1");
        assertThat(v.enterYm()).isEqualTo(LocalDate.of(2015, 3, 1));
        assertThat(v.gradYm()).isEqualTo(LocalDate.of(2019, 2, 1));
        assertThat(v.schoolTypeName()).isEqualTo("UNIVERSITY 이름");
        assertThat(v.graduateTypeName()).isEqualTo("GRADUATED 이름");
        assertThat(logs().get(0).getDetail()).isEqualTo("추가: UNIVERSITY 예시대학교");
    }

    @Test
    void 졸업_구분은_비워도_되고_값이_있으면_검사한다() {
        var v = service.createEducation("C001", 1, education("HIGH_SCHOOL", "예시고등학교", null, null, null), "hr1");
        assertThat(v.graduateTypeName()).isNull();
        assertThat(status(() -> service.createEducation("C001", 1,
                education("HIGH_SCHOOL", "예시고등학교", null, null, "NOPE"), "hr1"))).isEqualTo(400);
    }

    @Test
    void 졸업_연월이_입학_연월보다_빠르면_400() {
        assertThat(status(() -> service.createEducation("C001", 1,
                education("UNIVERSITY", "예시대학교", LocalDate.of(2019, 3, 1), LocalDate.of(2015, 2, 1), null),
                "hr1"))).isEqualTo(400);
        assertThat(educationStore).isEmpty();
    }

    @Test
    void 학력을_수정하고_삭제한다() {
        service.createEducation("C001", 1, education("UNIVERSITY", "예시대학교", null, null, null), "hr1");
        var v = service.updateEducation("C001", 1,
                education("HIGH_SCHOOL", "예시대학교", LocalDate.of(2010, 3, 1), LocalDate.of(2013, 2, 1), "GRADUATED"),
                "hr2");
        assertThat(v.schoolTypeName()).isEqualTo("HIGH_SCHOOL 이름");
        assertThat(logs().get(1).getDetail())
                .isEqualTo("수정: 학교 종류: UNIVERSITY→HIGH_SCHOOL, 입학 연월: null→2010-03-01,"
                        + " 졸업 연월: null→2013-02-01, 졸업 구분: null→GRADUATED");
        service.deleteEducation("C001", 1, "hr2");
        assertThat(educationStore).isEmpty();
        assertThat(logs().get(2).getDetail()).isEqualTo("삭제: HIGH_SCHOOL 예시대학교");
        assertThat(status(() -> service.deleteEducation("C001", 1, "hr2"))).isEqualTo(404);
    }

    // ── 자격 ──

    @Test
    void 자격을_등록하고_만료일이_취득일보다_빠르면_400() {
        var v = service.createLicense("C001", 1,
                license("NATIONAL_TECHNICAL", "예시기능사", LocalDate.of(2020, 5, 1), LocalDate.of(2027, 5, 1)), "hr1");
        assertThat(v.licenseTypeName()).isEqualTo("NATIONAL_TECHNICAL 이름");
        assertThat(v.expiryDate()).isEqualTo(LocalDate.of(2027, 5, 1));
        assertThat(status(() -> service.createLicense("C001", 1,
                license("NATIONAL_TECHNICAL", "예시기능사", LocalDate.of(2020, 5, 1), LocalDate.of(2019, 5, 1)),
                "hr1"))).isEqualTo(400);
        assertThat(status(() -> service.createLicense("C001", 1,
                license("NOPE", "예시기능사", null, null), "hr1"))).isEqualTo(400);
        assertThat(licenseStore).hasSize(1);
    }

    @Test
    void 만료일이_없는_자격도_등록된다() {
        var v = service.createLicense("C001", 1, license("NATIONAL_TECHNICAL", "예시면허증", LocalDate.of(2020, 5, 1), null),
                "hr1");
        assertThat(v.expiryDate()).isNull();
        assertThat(logs().get(0).getDetail()).isEqualTo("추가: NATIONAL_TECHNICAL 예시면허증");
    }

    // ── 만료 앞 자격 목록 (대시보드 위젯) ──

    @Test
    void 만료_앞_자격은_남은_일수와_만료일_순으로_사원이_없는_행은_건너뛴다() {
        service.createLicense("C001", 1, license("NATIONAL_TECHNICAL", "예시기능사", null, LocalDate.of(2026, 12, 1)), "hr1");
        service.createLicense("C001", 2, license("NATIONAL_TECHNICAL", "예시기능장", null, LocalDate.of(2026, 11, 20)), "hr1");
        // 기간 밖
        service.createLicense("C001", 1, license("NATIONAL_TECHNICAL", "예시전기사", null, LocalDate.of(2027, 1, 1)), "hr1");
        // 만료일 없는 것
        service.createLicense("C001", 1, license("NATIONAL_TECHNICAL", "예시면허증", null, null), "hr1");

        List<ExpiringLicenseView> views = service.expiringLicenses("C001", LocalDate.of(2026, 11, 12), 30);
        assertThat(views).extracting(ExpiringLicenseView::licenseName)
                .containsExactly("예시기능장", "예시기능사");
        assertThat(views.get(0).daysLeft()).isEqualTo(8);
        assertThat(views.get(1).daysLeft()).isEqualTo(19);
        assertThat(views.get(0).empNo()).isEqualTo("S01-2024-002");
        assertThat(views.get(0).empName()).isEqualTo("예시사원2");

        // 사원 조회에 걸리지 않는(삭제된 사원의) 자격 행은 건너뛴다
        HrLicense ghost = new HrLicense("C001", 3,
                new HrLicense.Terms("NATIONAL_TECHNICAL", "유령자격", null, null, LocalDate.of(2026, 11, 15), null),
                LocalDate.of(2026, 11, 12).atStartOfDay());
        ReflectionTestUtils.setField(ghost, "licenseId", 99L);
        licenseStore.put(99L, ghost);
        assertThat(service.expiringLicenses("C001", LocalDate.of(2026, 11, 12), 30))
                .extracting(ExpiringLicenseView::licenseName)
                .containsExactly("예시기능장", "예시기능사");
    }

    // ── 변경 이력 조회 ──

    @Test
    void 가져오기_되돌리기_이력에는_삭제한_사람과_시각과_사유가_남는다() {
        service.logImportUndo("C001", 1L, HrRecordChangeLog.Kind.FAMILY, 11L, "hr2", "가짜가족");
        ChangeView view = service.listChanges("C001", 1L).get(0);
        assertThat(view.changeKind()).isEqualTo("DELETE");
        assertThat(view.recordKind()).isEqualTo("FAMILY");
        assertThat(view.recordId()).isEqualTo(11L);
        assertThat(view.changedBy()).isEqualTo("hr2");
        assertThat(view.changedAt()).isNotNull();
        assertThat(view.detail()).contains("가져오기 되돌리기", "가짜가족");
    }

    @Test
    void 변경_이력은_최신_순으로_보여준다() {
        service.createFamily("C001", 1, family("SPOUSE", "배우자", true, false), "hr1");
        service.createFamily("C001", 1, family("CHILD", "자식", true, true), "hr1");
        service.deleteFamily("C001", 1, "hr1");
        List<ChangeView> views = service.listChanges("C001", 1);
        assertThat(views).extracting(ChangeView::logId).containsExactly(3L, 2L, 1L);
        assertThat(views.get(2).recordKind()).isEqualTo("FAMILY");
        assertThat(views.get(2).changeKind()).isEqualTo("CREATE");
        assertThat(views.get(0).changeKind()).isEqualTo("DELETE");
        assertThat(views.get(0).recordId()).isEqualTo(1L);
        assertThat(views.get(2).changedAt()).isNotNull();
    }

    // ── 가져오기 행 검사 (저장 없이) ──

    @Test
    void 행_검사는_저장하지_않고_코드와_순서만_본다() {
        service.checkFamily("C001", family("SPOUSE", "배우자", true, false));
        service.checkEducation("C001", education("UNIVERSITY", "예시대학교", null, null, null));
        service.checkLicense("C001", license("NATIONAL_TECHNICAL", "예시기능사", null, null));
        assertThat(familyStore).isEmpty();
        assertThat(educationStore).isEmpty();
        assertThat(licenseStore).isEmpty();
        assertThat(status(() -> service.checkEducation("C001",
                education("UNIVERSITY", "예시대학교", LocalDate.of(2019, 1, 1), LocalDate.of(2015, 2, 1), null))))
                        .isEqualTo(400);
    }
}