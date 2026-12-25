package com.glassehr.attendance;

import com.glassehr.attendance.WorkPatternDtos.AssignRequest;
import com.glassehr.attendance.WorkPatternDtos.AssignmentView;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternRequest;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenExempt;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근무유형·배정 API(#25).
 * <ul>
 *   <li>GET  /api/attendance/work-patterns — 근무유형 목록</li>
 *   <li>POST /api/attendance/work-patterns/check — 저장 없이 법정 기준 검사(화면 미리보기)</li>
 *   <li>POST /api/attendance/work-patterns — 근무유형 등록(위반 시 422)</li>
 *   <li>PUT  /api/attendance/work-patterns/{id} — 근무유형 수정(배정된 유형은 이름·사용 여부·비고만)</li>
 *   <li>DELETE /api/attendance/work-patterns/{id} — 참조 없을 때만 삭제, 쓰이면 409(#223)</li>
 *   <li>GET  /api/attendance/work-patterns/{id}/usages?table=&amp;page= — 사용처(#223)</li>
 *   <li>GET  /api/attendance/employees/{empId}/work-patterns — 사원 배정 이력</li>
 *   <li>GET  /api/attendance/employees/{empId}/work-patterns/effective?date= — 기준일 배정</li>
 *   <li>POST /api/attendance/employees/{empId}/work-patterns — 배정 추가(적용 시작일부터)</li>
 * </ul>
 * 권한(#19 AuthInterceptor): 근무유형 목록·미리보기는 로그인 사용자 모두(개인정보 없음), 근무유형 등록·수정과
 * 배정은 {@link Permission#EMP_WRITE}(관리자·인사), 사원 배정 조회는 {@link Permission#EMP_READ_ALL}(관리자·인사·급여).
 * 근로계약(#17)과 같은 구분이다. 배정 요청자는 서버가 확인한 {@link AuthUser}에서 받는다.
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance")
@Screen("workPatterns")
public class WorkPatternController {

    private final WorkPatternService service;
    private final WorkerTypeService workerTypes;

    public WorkPatternController(WorkPatternService service, WorkerTypeService workerTypes) {
        this.service = service;
        this.workerTypes = workerTypes;
    }

    /**
     * 1주 소정근로시간(근로계약·근무유형)으로 근로자 유형과 주휴·연차 적용 안내(#158). 법인은 세션에서만 받는다.
     * 기준값(legal_rate)이 그 날짜에 없거나 시간이 없으면 204.
     */
    @RequiresPermission
    @ScreenExempt("근로자 유형 안내는 개인정보 없는 공통 조회(지금처럼 로그인 사용자 모두, #249)")
    @GetMapping("/worker-type")
    public ResponseEntity<WorkerTypeService.WorkerTypeView> workerType(
            @RequestParam("weeklyMinutes") int weeklyMinutes,
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        WorkerTypeService.WorkerTypeView v = workerTypes.describe(user.enterCd(), weeklyMinutes,
                date != null ? date : service.today());
        return v == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(v);
    }

    @RequiresPermission
    @ScreenExempt("근무유형 관리·육아휴직(단축 근무유형 고르기) 등 여러 화면이 읽는 개인정보 없는 목록(지금처럼 로그인 사용자 모두, #249)")
    @GetMapping("/work-patterns")
    public List<WorkPatternView> list(AuthUser user) {
        return service.list(user.enterCd());
    }

    // 저장 없는 법정 기준 검사(설계 3.4 의 '조회'). 지금처럼 로그인 사용자 모두가 부를 수 있게 화면 검사에서 뺀다(#249).
    @RequiresPermission
    @ScreenExempt("저장 없는 근무유형 법정 기준 검사(개인정보 없음, 지금처럼 로그인 사용자 모두, #249)")
    @PostMapping("/work-patterns/check")
    @com.glassehr.auth.ReadOnlyQuery
    public Map<String, Object> check(@Valid @RequestBody WorkPatternRequest req) {
        WorkPatternRules.Result r = service.check(req.spec());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", r.ok());
        m.put("dailyContractMinutes", r.dailyContractMinutes());
        m.put("weeklyContractMinutes", r.weeklyContractMinutes());
        m.put("violations", WorkPatternDtos.ViolationView.of(r.violations()));
        return m;
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/work-patterns")
    @ResponseStatus(HttpStatus.CREATED)
    public WorkPatternView create(@Valid @RequestBody WorkPatternRequest req, AuthUser user) {
        return service.create(user.enterCd(), req);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping("/work-patterns/{patternId}")
    public WorkPatternView update(@PathVariable long patternId, @Valid @RequestBody WorkPatternRequest req,
            AuthUser user) {
        return service.update(user.enterCd(), patternId, req);
    }

    /** 참조 없는 근무유형만 삭제(204), 쓰인 유형은 409 + 사용처 건수(#223). */
    @RequiresPermission(Permission.EMP_WRITE)
    @DeleteMapping("/work-patterns/{patternId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long patternId, AuthUser user) {
        service.delete(user.enterCd(), patternId);
    }

    /** table 이 없으면 테이블별 건수, 있으면 그 테이블의 행 목록(EMP_READ_ALL 필요). 공통코드 사용처와 같은 모양. */
    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping("/work-patterns/{patternId}/usages")
    public Object usages(@PathVariable long patternId,
            @RequestParam(name = "table", required = false) String table,
            @RequestParam(name = "page", defaultValue = "0") int page, AuthUser user) {
        boolean rowsVisible = user.has(Permission.EMP_READ_ALL);
        if (table == null || table.isBlank()) {
            return service.usages(user.enterCd(), patternId, rowsVisible);
        }
        if (!rowsVisible) {
            throw new AttendanceException(HttpStatus.FORBIDDEN,
                    "사용처 사원 목록은 전체 사원 조회 권한이 있어야 볼 수 있어요. 건수만 볼 수 있어요", List.of());
        }
        return service.usageRows(user.enterCd(), patternId, table, page);
    }

    // 사원 배정 조회는 지금처럼 전체 조회 권한자(급여 포함)가 볼 수 있게 근태 마감 화면(조회 = EMP_READ_ALL 포함)도 나열한다(#249).
    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"workPatterns", "attendanceClosing"})
    @GetMapping("/employees/{empId}/work-patterns")
    public List<AssignmentView> history(@PathVariable long empId, AuthUser user) {
        return service.history(user.enterCd(), empId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"workPatterns", "attendanceClosing"})
    @GetMapping("/employees/{empId}/work-patterns/effective")
    public ResponseEntity<AssignmentView> effective(@PathVariable long empId,
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.effective(user.enterCd(), empId, date != null ? date : service.today())
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/employees/{empId}/work-patterns")
    @ResponseStatus(HttpStatus.CREATED)
    public AssignmentView assign(@PathVariable long empId, @Valid @RequestBody AssignRequest req, AuthUser user) {
        return service.assign(user.enterCd(), empId, req, user.loginId());
    }
}
