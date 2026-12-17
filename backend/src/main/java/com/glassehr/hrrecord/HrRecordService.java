package com.glassehr.hrrecord;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 가족·학력·자격 정보 관리 (#292).
 *
 * <p>enterCd(법인)는 항상 세션에서 온 값만 쓴다. 사원이 없으면 404, 코드 값이 없거나
 * 사용 중이 아니면 400. 모든 쓰기에는 변경 이력(hr_record_change_log)을 같은
 * 트랜잭션에 append 한다.</p>
 */
@Service
@Transactional(readOnly = true)
public class HrRecordService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final HrFamilyRepository families;
    private final HrEducationRepository educations;
    private final HrLicenseRepository licenses;
    private final HrRecordChangeLogRepository changeLogs;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final Clock clock;

    @Autowired
    public HrRecordService(HrFamilyRepository families, HrEducationRepository educations,
            HrLicenseRepository licenses, HrRecordChangeLogRepository changeLogs,
            EmployeeRepository employees, CommonCodeRepository codes) {
        this(families, educations, licenses, changeLogs, employees, codes, Clock.system(SEOUL));
    }

    HrRecordService(HrFamilyRepository families, HrEducationRepository educations, HrLicenseRepository licenses,
            HrRecordChangeLogRepository changeLogs, EmployeeRepository employees, CommonCodeRepository codes,
            Clock clock) {
        this.families = families;
        this.educations = educations;
        this.licenses = licenses;
        this.changeLogs = changeLogs;
        this.employees = employees;
        this.codes = codes;
        this.clock = clock.withZone(SEOUL);
    }

    // ── 가족 ──

    public List<HrRecordDtos.FamilyView> listFamily(String enterCd, long empId) {
        loadEmployee(enterCd, empId);
        List<HrRecordDtos.FamilyView> views = new ArrayList<>();
        for (HrFamily f : families.findByEnterCdAndEmpIdOrderByFamilyIdAsc(enterCd, empId)) {
            views.add(HrRecordDtos.FamilyView.of(f, lookupCode(enterCd, CodeGroups.FAMILY_RELATION,
                    f.getRelationCode(), "가족 관계").getCodeName()));
        }
        return views;
    }

    @Transactional
    public HrRecordDtos.FamilyView createFamily(String enterCd, long empId, HrRecordDtos.FamilyRequest req,
            String actorId) {
        Employee e = loadEmployee(enterCd, empId);
        HrFamily.Terms t = familyTerms(enterCd, req);
        HrFamily saved = families.saveAndFlush(new HrFamily(e.getEnterCd(), empId, t, now()));
        appendLog(enterCd, empId, HrRecordChangeLog.Kind.FAMILY, saved.getFamilyId(),
                HrRecordChangeLog.Change.CREATE, actorId, "추가: " + familySummary(t));
        return HrRecordDtos.FamilyView.of(saved, lookupCode(enterCd, CodeGroups.FAMILY_RELATION,
                saved.getRelationCode(), "가족 관계").getCodeName());
    }

    @Transactional
    public HrRecordDtos.FamilyView updateFamily(String enterCd, long familyId, HrRecordDtos.FamilyRequest req,
            String actorId) {
        HrFamily f = families.findByEnterCdAndFamilyId(enterCd, familyId)
                .orElseThrow(() -> HrRecordException.notFound("가족 기록이 없어요: " + familyId));
        HrFamily.Terms before = f.terms();
        HrFamily.Terms t = familyTerms(enterCd, req);
        f.update(t, now());
        appendLog(enterCd, f.getEmpId(), HrRecordChangeLog.Kind.FAMILY, familyId,
                HrRecordChangeLog.Change.UPDATE, actorId, "수정: " + familyDiff(before, t));
        return HrRecordDtos.FamilyView.of(f, lookupCode(enterCd, CodeGroups.FAMILY_RELATION,
                f.getRelationCode(), "가족 관계").getCodeName());
    }

    @Transactional
    public void deleteFamily(String enterCd, long familyId, String actorId) {
        HrFamily f = families.findByEnterCdAndFamilyId(enterCd, familyId)
                .orElseThrow(() -> HrRecordException.notFound("가족 기록이 없어요: " + familyId));
        String summary = familySummary(f.terms());
        families.delete(f);
        appendLog(enterCd, f.getEmpId(), HrRecordChangeLog.Kind.FAMILY, familyId,
                HrRecordChangeLog.Change.DELETE, actorId, "삭제: " + summary);
    }

    // ── 학력 ──

    public List<HrRecordDtos.EducationView> listEducation(String enterCd, long empId) {
        loadEmployee(enterCd, empId);
        List<HrRecordDtos.EducationView> views = new ArrayList<>();
        for (HrEducation e : educations.findByEnterCdAndEmpIdOrderByEnterYmAscEducationIdAsc(enterCd, empId)) {
            views.add(HrRecordDtos.EducationView.of(e,
                    lookupCode(enterCd, CodeGroups.SCHOOL_TYPE, e.getSchoolTypeCode(), "학교 종류").getCodeName(),
                    optionalCodeName(enterCd, CodeGroups.GRADUATION_TYPE, e.getGraduateTypeCode(), "졸업 구분")));
        }
        return views;
    }

    @Transactional
    public HrRecordDtos.EducationView createEducation(String enterCd, long empId,
            HrRecordDtos.EducationRequest req, String actorId) {
        Employee e = loadEmployee(enterCd, empId);
        HrEducation.Terms t = educationTerms(enterCd, req);
        HrEducation saved = educations.saveAndFlush(new HrEducation(e.getEnterCd(), empId, t, now()));
        appendLog(enterCd, empId, HrRecordChangeLog.Kind.EDUCATION, saved.getEducationId(),
                HrRecordChangeLog.Change.CREATE, actorId, "추가: " + educationSummary(t));
        return HrRecordDtos.EducationView.of(saved,
                lookupCode(enterCd, CodeGroups.SCHOOL_TYPE, saved.getSchoolTypeCode(), "학교 종류").getCodeName(),
                optionalCodeName(enterCd, CodeGroups.GRADUATION_TYPE, saved.getGraduateTypeCode(), "졸업 구분"));
    }

    @Transactional
    public HrRecordDtos.EducationView updateEducation(String enterCd, long educationId,
            HrRecordDtos.EducationRequest req, String actorId) {
        HrEducation e = educations.findByEnterCdAndEducationId(enterCd, educationId)
                .orElseThrow(() -> HrRecordException.notFound("학력 기록이 없어요: " + educationId));
        HrEducation.Terms before = e.terms();
        HrEducation.Terms t = educationTerms(enterCd, req);
        e.update(t, now());
        appendLog(enterCd, e.getEmpId(), HrRecordChangeLog.Kind.EDUCATION, educationId,
                HrRecordChangeLog.Change.UPDATE, actorId, "수정: " + educationDiff(before, t));
        return HrRecordDtos.EducationView.of(e,
                lookupCode(enterCd, CodeGroups.SCHOOL_TYPE, e.getSchoolTypeCode(), "학교 종류").getCodeName(),
                optionalCodeName(enterCd, CodeGroups.GRADUATION_TYPE, e.getGraduateTypeCode(), "졸업 구분"));
    }

    @Transactional
    public void deleteEducation(String enterCd, long educationId, String actorId) {
        HrEducation e = educations.findByEnterCdAndEducationId(enterCd, educationId)
                .orElseThrow(() -> HrRecordException.notFound("학력 기록이 없어요: " + educationId));
        String summary = educationSummary(e.terms());
        educations.delete(e);
        appendLog(enterCd, e.getEmpId(), HrRecordChangeLog.Kind.EDUCATION, educationId,
                HrRecordChangeLog.Change.DELETE, actorId, "삭제: " + summary);
    }

    // ── 자격 ──

    public List<HrRecordDtos.LicenseView> listLicense(String enterCd, long empId) {
        loadEmployee(enterCd, empId);
        List<HrRecordDtos.LicenseView> views = new ArrayList<>();
        for (HrLicense l : licenses.findByEnterCdAndEmpIdOrderByExpiryDateAscLicenseIdAsc(enterCd, empId)) {
            views.add(HrRecordDtos.LicenseView.of(l, lookupCode(enterCd, CodeGroups.LICENSE_TYPE,
                    l.getLicenseTypeCode(), "자격 종류").getCodeName()));
        }
        return views;
    }

    @Transactional
    public HrRecordDtos.LicenseView createLicense(String enterCd, long empId, HrRecordDtos.LicenseRequest req,
            String actorId) {
        Employee e = loadEmployee(enterCd, empId);
        HrLicense.Terms t = licenseTerms(enterCd, req);
        HrLicense saved = licenses.saveAndFlush(new HrLicense(e.getEnterCd(), empId, t, now()));
        appendLog(enterCd, empId, HrRecordChangeLog.Kind.LICENSE, saved.getLicenseId(),
                HrRecordChangeLog.Change.CREATE, actorId, "추가: " + licenseSummary(t));
        return HrRecordDtos.LicenseView.of(saved, lookupCode(enterCd, CodeGroups.LICENSE_TYPE,
                saved.getLicenseTypeCode(), "자격 종류").getCodeName());
    }

    @Transactional
    public HrRecordDtos.LicenseView updateLicense(String enterCd, long licenseId, HrRecordDtos.LicenseRequest req,
            String actorId) {
        HrLicense l = licenses.findByEnterCdAndLicenseId(enterCd, licenseId)
                .orElseThrow(() -> HrRecordException.notFound("자격 기록이 없어요: " + licenseId));
        HrLicense.Terms before = l.terms();
        HrLicense.Terms t = licenseTerms(enterCd, req);
        l.update(t, now());
        appendLog(enterCd, l.getEmpId(), HrRecordChangeLog.Kind.LICENSE, licenseId,
                HrRecordChangeLog.Change.UPDATE, actorId, "수정: " + licenseDiff(before, t));
        return HrRecordDtos.LicenseView.of(l, lookupCode(enterCd, CodeGroups.LICENSE_TYPE,
                l.getLicenseTypeCode(), "자격 종류").getCodeName());
    }

    @Transactional
    public void deleteLicense(String enterCd, long licenseId, String actorId) {
        HrLicense l = licenses.findByEnterCdAndLicenseId(enterCd, licenseId)
                .orElseThrow(() -> HrRecordException.notFound("자격 기록이 없어요: " + licenseId));
        String summary = licenseSummary(l.terms());
        licenses.delete(l);
        appendLog(enterCd, l.getEmpId(), HrRecordChangeLog.Kind.LICENSE, licenseId,
                HrRecordChangeLog.Change.DELETE, actorId, "삭제: " + summary);
    }

    // ── 만료 앞 자격 목록 (대시보드 위젯, #292) ──

    /** 만료일이 {@code today + days} 이하인(지난 만료 포함) 사원별 자격. 만료일 Soon 순. */
    public List<HrRecordDtos.ExpiringLicenseView> expiringLicenses(String enterCd, LocalDate today, int days) {
        List<HrLicense> rows = licenses.findByEnterCdAndExpiryDateLessThanEqualOrderByExpiryDateAscLicenseIdAsc(
                enterCd, today.plusDays(days));
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> empIds = rows.stream().map(HrLicense::getEmpId).distinct().toList();
        var byId = new java.util.HashMap<Long, Employee>();
        for (Employee e : employees.findByEnterCdAndEmpIdIn(enterCd, empIds)) {
            byId.put(e.getEmpId(), e);
        }
        List<HrRecordDtos.ExpiringLicenseView> views = new ArrayList<>();
        for (HrLicense l : rows) {
            Employee e = byId.get(l.getEmpId());
            if (e == null) {
                continue;
            }
            views.add(new HrRecordDtos.ExpiringLicenseView(l.getLicenseId(), l.getEmpId(), e.getEmpNo(),
                    e.getName(), l.getLicenseTypeCode(),
                    lookupCode(enterCd, CodeGroups.LICENSE_TYPE, l.getLicenseTypeCode(), "자격 종류").getCodeName(),
                    l.getLicenseName(), l.getExpiryDate(), ChronoUnit.DAYS.between(today, l.getExpiryDate())));
        }
        return views;
    }

    // ── 변경 이력 ──

    public List<HrRecordDtos.ChangeView> listChanges(String enterCd, long empId) {
        loadEmployee(enterCd, empId);
        List<HrRecordDtos.ChangeView> views = new ArrayList<>();
        for (HrRecordChangeLog log : changeLogs.findByEnterCdAndEmpIdOrderByLogIdDesc(enterCd, empId)) {
            views.add(HrRecordDtos.ChangeView.of(log));
        }
        return views;
    }

    // ── 가져오기 행 검사용 (저장 없이 코드·순서만 검사, #292) ──

    public void checkFamily(String enterCd, HrRecordDtos.FamilyRequest req) {
        familyTerms(enterCd, req);
    }

    public void checkEducation(String enterCd, HrRecordDtos.EducationRequest req) {
        educationTerms(enterCd, req);
    }

    public void checkLicense(String enterCd, HrRecordDtos.LicenseRequest req) {
        licenseTerms(enterCd, req);
    }

    // ── 내부 ──

    private Employee loadEmployee(String enterCd, long empId) {
        return employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> HrRecordException.notFound("사원이 없어요: " + empId));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private CommonCode lookupCode(String enterCd, String group, String code, String label) {
        CommonCode c = codes.findByEnterCdAndGroupCodeAndCode(enterCd, group, code).orElse(null);
        if (c == null) {
            throw HrRecordException.badRequest("없는 " + label + " 코드예요: " + code);
        }
        return c;
    }

    private void requireActiveCode(String enterCd, String group, String code, String label) {
        CommonCode c = lookupCode(enterCd, group, code, label);
        if (!c.isActive()) {
            throw HrRecordException.badRequest("사용하지 않는 " + label + " 코드예요: " + code);
        }
    }

    /** 선택 코드는 비면 그냥 건너뛴다. 값이 있으면 필수 코드와 같은 검사를 한다. */
    private String optionalCodeName(String enterCd, String group, String code, String label) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return lookupCode(enterCd, group, code, label).getCodeName();
    }

    private HrFamily.Terms familyTerms(String enterCd, HrRecordDtos.FamilyRequest req) {
        requireActiveCode(enterCd, CodeGroups.FAMILY_RELATION, req.relationCode(), "가족 관계");
        return new HrFamily.Terms(req.relationCode(), req.name().trim(), req.birthDate(),
                Boolean.TRUE.equals(req.live()), Boolean.TRUE.equals(req.support()), blankToNull(req.note()));
    }

    private HrEducation.Terms educationTerms(String enterCd, HrRecordDtos.EducationRequest req) {
        requireActiveCode(enterCd, CodeGroups.SCHOOL_TYPE, req.schoolTypeCode(), "학교 종류");
        if (req.graduateTypeCode() != null && !req.graduateTypeCode().isBlank()) {
            requireActiveCode(enterCd, CodeGroups.GRADUATION_TYPE, req.graduateTypeCode(), "졸업 구분");
        }
        LocalDate enterYm = HrEducation.atFirstOfMonth(req.enterYm());
        LocalDate gradYm = HrEducation.atFirstOfMonth(req.gradYm());
        if (enterYm != null && gradYm != null && gradYm.isBefore(enterYm)) {
            throw HrRecordException.badRequest("졸업 연월은 입학 연월보다 빠를 수 없어요");
        }
        return new HrEducation.Terms(req.schoolTypeCode(), req.schoolName().trim(), blankToNull(req.major()),
                enterYm, gradYm, blankToNull(req.graduateTypeCode()), blankToNull(req.note()));
    }

    private HrLicense.Terms licenseTerms(String enterCd, HrRecordDtos.LicenseRequest req) {
        requireActiveCode(enterCd, CodeGroups.LICENSE_TYPE, req.licenseTypeCode(), "자격 종류");
        if (req.acquiredDate() != null && req.expiryDate() != null && req.expiryDate().isBefore(req.acquiredDate())) {
            throw HrRecordException.badRequest("만료일은 취득일보다 빠를 수 없어요");
        }
        return new HrLicense.Terms(req.licenseTypeCode(), req.licenseName().trim(), blankToNull(req.issuer()),
                req.acquiredDate(), req.expiryDate(), blankToNull(req.licenseNo()));
    }

    @Transactional
    public void logImportUndo(String enterCd, long empId, HrRecordChangeLog.Kind kind, long recordId,
            String actorId, String label) {
        appendLog(enterCd, empId, kind, recordId, HrRecordChangeLog.Change.DELETE, actorId, "가져오기 되돌리기로 삭제: " + label);
    }

    private void appendLog(String enterCd, long empId, HrRecordChangeLog.Kind kind, Long recordId,
            HrRecordChangeLog.Change change, String actorId, String detail) {
        String truncated = detail.length() > 2000 ? detail.substring(0, 2000) : detail;
        changeLogs.saveAndFlush(new HrRecordChangeLog(enterCd, empId, kind, recordId, change, now(), actorId,
                truncated));
    }

    private static String familySummary(HrFamily.Terms t) {
        return t.relationCode() + " " + t.name();
    }

    private static String familyDiff(HrFamily.Terms before, HrFamily.Terms after) {
        List<String> parts = new ArrayList<>();
        diffLine(parts, "관계", before.relationCode(), after.relationCode());
        diffLine(parts, "이름", before.name(), after.name());
        diffLine(parts, "생년월일", before.birthDate(), after.birthDate());
        diffFlag(parts, "동거", before.live(), after.live());
        diffFlag(parts, "부양", before.support(), after.support());
        diffLine(parts, "메모", before.note(), after.note());
        return parts.isEmpty() ? "변경 없음" : String.join(", ", parts);
    }

    private static String educationSummary(HrEducation.Terms t) {
        return t.schoolTypeCode() + " " + t.schoolName();
    }

    private static String educationDiff(HrEducation.Terms before, HrEducation.Terms after) {
        List<String> parts = new ArrayList<>();
        diffLine(parts, "학교 종류", before.schoolTypeCode(), after.schoolTypeCode());
        diffLine(parts, "학교명", before.schoolName(), after.schoolName());
        diffLine(parts, "전공", before.major(), after.major());
        diffLine(parts, "입학 연월", before.enterYm(), after.enterYm());
        diffLine(parts, "졸업 연월", before.gradYm(), after.gradYm());
        diffLine(parts, "졸업 구분", before.graduateTypeCode(), after.graduateTypeCode());
        diffLine(parts, "메모", before.note(), after.note());
        return parts.isEmpty() ? "변경 없음" : String.join(", ", parts);
    }

    private static String licenseSummary(HrLicense.Terms t) {
        return t.licenseTypeCode() + " " + t.licenseName();
    }

    private static String licenseDiff(HrLicense.Terms before, HrLicense.Terms after) {
        List<String> parts = new ArrayList<>();
        diffLine(parts, "자격 종류", before.licenseTypeCode(), after.licenseTypeCode());
        diffLine(parts, "자격명", before.licenseName(), after.licenseName());
        diffLine(parts, "발급기관", before.issuer(), after.issuer());
        diffLine(parts, "취득일", before.acquiredDate(), after.acquiredDate());
        diffLine(parts, "만료일", before.expiryDate(), after.expiryDate());
        diffLine(parts, "자격증 번호", before.licenseNo(), after.licenseNo());
        return parts.isEmpty() ? "변경 없음" : String.join(", ", parts);
    }

    private static void diffLine(List<String> parts, String label, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            parts.add(label + ": " + before + "→" + after);
        }
    }

    private static void diffFlag(List<String> parts, String label, boolean before, boolean after) {
        if (before != after) {
            parts.add(label + ": " + (before ? "Y" : "N") + "→" + (after ? "Y" : "N"));
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}