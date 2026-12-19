package com.glassehr.hrrecord;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog.Action;
import com.glassehr.auth.PrivacyAccessLog.Item;
import com.glassehr.auth.PrivacyAccessLog.Result;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.hrrecord.HrRecordDtos.ChangeView;
import com.glassehr.hrrecord.HrRecordDtos.EducationRequest;
import com.glassehr.hrrecord.HrRecordDtos.EducationView;
import com.glassehr.hrrecord.HrRecordDtos.ExpiringLicenseView;
import com.glassehr.hrrecord.HrRecordDtos.FamilyRequest;
import com.glassehr.hrrecord.HrRecordDtos.FamilyView;
import com.glassehr.hrrecord.HrRecordDtos.LicenseRequest;
import com.glassehr.hrrecord.HrRecordDtos.LicenseView;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 가족·학력·자격 정보 관리 API (#292).
 *
 * <p>조회는 {@code EMP_READ_ALL} 또는 {@code EMP_READ_SELF}(본인 기록만), 등록·수정·삭제는
 * {@code EMP_WRITE}(인사·관리자). 법인은 로그인 세션의 현재 법인({@link AuthUser#enterCd()})으로만
 * 정한다(#124). 다른 법인 사원·기록 ID 는 404, 남의 기록 조회는 403.</p>
 * <ul>
 *   <li>GET    /api/employees/{empId}/family-records — 가족 목록</li>
 *   <li>POST   /api/employees/{empId}/family-records — 가족 등록</li>
 *   <li>PUT    /api/hr-records/family/{familyId} — 가족 수정</li>
 *   <li>DELETE /api/hr-records/family/{familyId} — 가족 삭제</li>
 *   <li>GET    /api/employees/{empId}/educations — 학력 목록</li>
 *   <li>POST   /api/employees/{empId}/educations — 학력 등록</li>
 *   <li>PUT    /api/hr-records/education/{educationId} — 학력 수정</li>
 *   <li>DELETE /api/hr-records/education/{educationId} — 학력 삭제</li>
 *   <li>GET    /api/employees/{empId}/licenses — 자격 목록</li>
 *   <li>POST   /api/employees/{empId}/licenses — 자격 등록</li>
 *   <li>PUT    /api/hr-records/license/{licenseId} — 자격 수정</li>
 *   <li>DELETE /api/hr-records/license/{licenseId} — 자격 삭제</li>
 *   <li>GET    /api/employees/{empId}/record-changes — 가족·학력·자격 변경 이력</li>
 *   <li>GET    /api/licenses/expiring?days=30 — {days}일 안에 만료(지난 만료 포함)되는 자격 목록(인사 전용)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.HR)
// 가족·학력·자격·변경 이력은 인사정보 화면, 자격 만료 위젯은 홈에서도 본다(#252).
@Screen("people")
public class HrRecordController {

    private static final ZoneId ZONE_SEOUL = ZoneId.of("Asia/Seoul");

    private final HrRecordService service;

    private final PrivacyAccessLogger privacyLog;

    public HrRecordController(HrRecordService service, PrivacyAccessLogger privacyLog) {
        this.privacyLog = privacyLog;
        this.service = service;
    }

    // ── 가족 ──

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_SELF})
    @PrivacyAudit(item = Item.EMP_PERSONAL, action = Action.VIEW)
    @GetMapping("/api/employees/{empId}/family-records")
    public List<FamilyView> listFamily(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        return read(user, empId, http.getRequestURI(), () -> service.listFamily(user.enterCd(), empId));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/employees/{empId}/family-records")
    public FamilyView createFamily(@PathVariable long empId, @Valid @RequestBody FamilyRequest req, AuthUser user) {
        return service.createFamily(user.enterCd(), empId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping("/api/hr-records/family/{familyId}")
    public FamilyView updateFamily(@PathVariable long familyId, @Valid @RequestBody FamilyRequest req,
            AuthUser user) {
        return service.updateFamily(user.enterCd(), familyId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @DeleteMapping("/api/hr-records/family/{familyId}")
    public void deleteFamily(@PathVariable long familyId, AuthUser user) {
        service.deleteFamily(user.enterCd(), familyId, user.loginId());
    }

    // ── 학력 ──

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_SELF})
    @PrivacyAudit(item = Item.EMP_PERSONAL, action = Action.VIEW)
    @GetMapping("/api/employees/{empId}/educations")
    public List<EducationView> listEducation(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        return read(user, empId, http.getRequestURI(), () -> service.listEducation(user.enterCd(), empId));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/employees/{empId}/educations")
    public EducationView createEducation(@PathVariable long empId, @Valid @RequestBody EducationRequest req,
            AuthUser user) {
        return service.createEducation(user.enterCd(), empId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping("/api/hr-records/education/{educationId}")
    public EducationView updateEducation(@PathVariable long educationId, @Valid @RequestBody EducationRequest req,
            AuthUser user) {
        return service.updateEducation(user.enterCd(), educationId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @DeleteMapping("/api/hr-records/education/{educationId}")
    public void deleteEducation(@PathVariable long educationId, AuthUser user) {
        service.deleteEducation(user.enterCd(), educationId, user.loginId());
    }

    // ── 자격 ──

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_SELF})
    @PrivacyAudit(item = Item.EMP_PERSONAL, action = Action.VIEW)
    @GetMapping("/api/employees/{empId}/licenses")
    public List<LicenseView> listLicense(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        return read(user, empId, http.getRequestURI(), () -> service.listLicense(user.enterCd(), empId));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/employees/{empId}/licenses")
    public LicenseView createLicense(@PathVariable long empId, @Valid @RequestBody LicenseRequest req,
            AuthUser user) {
        return service.createLicense(user.enterCd(), empId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping("/api/hr-records/license/{licenseId}")
    public LicenseView updateLicense(@PathVariable long licenseId, @Valid @RequestBody LicenseRequest req,
            AuthUser user) {
        return service.updateLicense(user.enterCd(), licenseId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @DeleteMapping("/api/hr-records/license/{licenseId}")
    public void deleteLicense(@PathVariable long licenseId, AuthUser user) {
        service.deleteLicense(user.enterCd(), licenseId, user.loginId());
    }

    // ── 변경 이력 · 만료 앞 자격 ──

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_SELF})
    @PrivacyAudit(item = Item.EMP_PERSONAL, action = Action.VIEW)
    @GetMapping("/api/employees/{empId}/record-changes")
    public List<ChangeView> listChanges(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        return read(user, empId, http.getRequestURI(), () -> service.listChanges(user.enterCd(), empId));
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @PrivacyAudit(item = Item.EMP_PERSONAL, action = Action.VIEW)
    @Screen({"home", "people"})
    @GetMapping("/api/licenses/expiring")
    public List<ExpiringLicenseView> expiringLicenses(@RequestParam(defaultValue = "30") int days, AuthUser user,
            HttpServletRequest http) {
        if (days < 0 || days > 365) {
            throw HrRecordException.badRequest("일수는 0~365 사이예요");
        }
        var rows = service.expiringLicenses(user.enterCd(), LocalDate.now(ZONE_SEOUL), days);
        privacyLog.logEach(user, rows.stream().map(ExpiringLicenseView::empId).distinct().toList(),
                Item.EMP_PERSONAL, Action.VIEW, http.getRequestURI());
        return rows;
    }

    /** EMP_READ_ALL 이 아니면 본인 기록만. 남의 empId 로 부르면 403. */
    private <T> List<T> read(AuthUser user, long empId, String path, Supplier<List<T>> query) {
        if (!user.has(Permission.EMP_READ_ALL) && !user.isSelf(empId)) {
            privacyLog.log(user, empId, Item.EMP_PERSONAL, Action.VIEW, Result.DENIED, path);
            throw HrRecordException.forbidden("본인 기록만 볼 수 있어요");
        }
        List<T> rows;
        try {
            rows = query.get();
        } catch (HrRecordException ex) {
            if (ex.status() == HttpStatus.NOT_FOUND) {
                privacyLog.log(user, empId, Item.EMP_PERSONAL, Action.VIEW, Result.NOT_FOUND, path);
            }
            throw ex;
        }
        privacyLog.log(user, empId, Item.EMP_PERSONAL, Action.VIEW, Result.SUCCESS, path);
        return rows;
    }
}
