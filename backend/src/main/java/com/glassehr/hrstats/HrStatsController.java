package com.glassehr.hrstats;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.hrstats.HrStatsDtos.Export;
import com.glassehr.hrstats.HrStatsDtos.HeadcountFilter;
import com.glassehr.hrstats.HrStatsDtos.HeadcountView;
import com.glassehr.hrstats.HrStatsDtos.TrendsView;
import com.glassehr.tenant.TenantModules;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 기본 인원현황 API(#293). 법인은 세션에서만 꺼낸다(user.enterCd) — 요청으로 받지 않는다.
 * 권한: 인사담당(EMP_READ_ALL) 법인 전체, 부서장(EMP_READ_DEPT) 맡은 부서·하위(서비스에서 범위 검사).
 * 내려받기는 집계 CSV라 개인 데이터가 없고, 다운로드 대상자 로그(EMP_LIST)는 사원 단위가 아니라 남기지 않는다.
 */
@RestController
@RequestMapping("/api/hr-stats")
@RequiresModule(TenantModules.HR)
@Screen("hrStats")
public class HrStatsController {

    private final HrStatsService service;

    public HrStatsController(HrStatsService service) {
        this.service = service;
    }

    /** 기준일 인원현황. asOf 필수, 부서는 deptId(없으면 보는 범위 전체)·includeSub, 나머지는 선택 필터. */
    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @GetMapping("/headcount")
    public HeadcountView headcount(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) Long deptId,
            @RequestParam(defaultValue = "true") boolean includeSub,
            @RequestParam(required = false) String employmentTypeCode,
            @RequestParam(required = false) String siteCode,
            @RequestParam(required = false) String gender,
            @RequestParam(required = false) String gradeCode,
            @RequestParam(required = false) String titleCode,
            AuthUser user) {
        return service.headcount(user, asOf,
                new HeadcountFilter(deptId, includeSub, employmentTypeCode, siteCode, gender, gradeCode, titleCode));
    }

    /** 기준일 인원현황 CSV(엑셀에서 열 수 있음). */
    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @GetMapping("/headcount/export")
    public ResponseEntity<byte[]> exportHeadcount(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) Long deptId,
            @RequestParam(defaultValue = "true") boolean includeSub,
            @RequestParam(required = false) String employmentTypeCode,
            @RequestParam(required = false) String siteCode,
            @RequestParam(required = false) String gender,
            @RequestParam(required = false) String gradeCode,
            @RequestParam(required = false) String titleCode,
            AuthUser user) {
        return csv(service.exportHeadcount(user, asOf,
                new HeadcountFilter(deptId, includeSub, employmentTypeCode, siteCode, gender, gradeCode, titleCode)));
    }

    /** 기간(월)별 입사·퇴사·순증·퇴직 사유별·이직률. from~to 는 YYYY-MM, 최대 24개월. */
    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @GetMapping("/trends")
    public TrendsView trends(
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth from,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth to,
            @RequestParam(required = false) Long deptId,
            @RequestParam(defaultValue = "true") boolean includeSub,
            AuthUser user) {
        return service.trends(user, from, to, deptId, includeSub);
    }

    /** 기간 추이 CSV. */
    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @GetMapping("/trends/export")
    public ResponseEntity<byte[]> exportTrends(
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth from,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth to,
            @RequestParam(required = false) Long deptId,
            @RequestParam(defaultValue = "true") boolean includeSub,
            AuthUser user) {
        return csv(service.exportTrends(user, from, to, deptId, includeSub));
    }

    private static ResponseEntity<byte[]> csv(Export x) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }
}