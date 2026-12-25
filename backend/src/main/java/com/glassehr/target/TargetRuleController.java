package com.glassehr.target;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.ScreenExempt;
import com.glassehr.employee.BizSiteRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.target.TargetEvaluator.TargetPreview;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 대상자 조건 API(docs/common-parts-design.md 1.5).
 * <ul>
 *   <li>POST /api/target-rules/preview — 본문 {@code {rule, date, page, size, q}} → 기준일 대상 수와 사원 목록(사번·이름·소속, 페이지).</li>
 *   <li>GET /api/target-rules/sites — 조건 편집 화면에서 고를 사용 중인 사업장 목록(코드·이름).</li>
 * </ul>
 * 조건을 설정하는 화면(공통코드·사원·급여 설정·양식)을 쓰는 사람만 부른다. 명단은 전체 사원 조회 권한이 있을 때만, 없으면 인원만.
 * 법인은 세션에서만 꺼낸다. 다른 법인 사원·부서·코드를 조건에 넣으면 "없는 값" 400.
 */
@RestController
@RequiresModule(TenantModules.HR)
@RequestMapping("/api/target-rules")
@ScreenExempt("공통 조회 API로 기존 기능 권한 또는 양식 화면 조회 권한을 RequiresPermission에서 검사")
public class TargetRuleController {

    private final TargetEvaluator evaluator;
    private final OrgDeptService org;
    private final BizSiteRepository sites;

    public TargetRuleController(TargetEvaluator evaluator, OrgDeptService org, BizSiteRepository sites) {
        this.evaluator = evaluator;
        this.org = org;
        this.sites = sites;
    }

    /** 사업장 선택지. */
    public record SiteOption(String code, String name) {
    }

    // 휴가 발생 규칙 대상 편집(#343)도 사업장·미리보기를 쓴다. 사원 이름은 preview 의 maySeeNames 로 따로 가린다.
    // 급여 차수 대상자 조건(#416)도 같은 편집기를 쓴다. PAYROLL_CLOSE 는 명단 권한이 아니라 인원만 본다.
    @GetMapping("/sites")
    @RequiresPermission(value = {Permission.EMP_READ_ALL, Permission.EMP_WRITE, Permission.CODE_WRITE,
            Permission.ATTENDANCE_RECORD_POLICY_ADMIN, Permission.LEAVE_GRANT_MANAGE, Permission.PAYROLL_CLOSE},
            orViewScreen = "forms")
    public List<SiteOption> sites(AuthUser user) {
        return sites.findByEnterCdAndActiveTrueOrderBySiteCode(user.enterCd()).stream()
                .map(s -> new SiteOption(s.getSiteCode(), s.getSiteName())).toList();
    }

    /** 미리보기 요청. date 생략 시 서울 기준 오늘, size 기본 50(최대 200). */
    public record PreviewRequest(TargetRule rule, LocalDate date, @Min(0) Integer page,
            @Min(1) @Max(200) Integer size, @Size(max = 100) String q) {
    }

    @PostMapping("/preview")
    @com.glassehr.auth.ReadOnlyQuery
    @RequiresPermission(value = {Permission.EMP_READ_ALL, Permission.EMP_WRITE, Permission.CODE_WRITE,
            Permission.ATTENDANCE_RECORD_POLICY_ADMIN, Permission.LEAVE_GRANT_MANAGE, Permission.PAYROLL_CLOSE},
            orViewScreen = "forms")
    public TargetPreview preview(@Valid @RequestBody PreviewRequest req, AuthUser user) {
        LocalDate date = req.date() != null ? req.date() : org.today();
        int page = req.page() != null ? req.page() : 0;
        int size = req.size() != null ? req.size() : 50;
        boolean maySeeNames = user.hasAny(Permission.EMP_READ_ALL, Permission.ATTENDANCE_RECORD_POLICY_ADMIN);
        if (req.q() == null || req.q().isBlank()) {
            return evaluator.preview(user.enterCd(), req.rule(), date, page, size, maySeeNames);
        }
        // 이름·사번 검색(#393). 명단을 못 보는 사람에게는 어차피 items 가 없다.
        return evaluator.preview(user.enterCd(), req.rule(), date, page, size, maySeeNames, req.q());
    }
}
