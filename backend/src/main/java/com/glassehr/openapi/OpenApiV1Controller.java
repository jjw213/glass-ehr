package com.glassehr.openapi;

import com.glassehr.auth.RequiresModule;
import com.glassehr.openapi.OpenApiQueryService.AttendanceMonthItem;
import com.glassehr.openapi.OpenApiQueryService.BadQueryException;
import com.glassehr.openapi.OpenApiQueryService.DepartmentItem;
import com.glassehr.openapi.OpenApiQueryService.EmployeeItem;
import com.glassehr.openapi.OpenApiQueryService.Page;
import com.glassehr.tenant.TenantModules;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 고객사 Open API 읽기(#203). 인증은 API 키(Authorization: Bearer)만 — {@link OpenApiKeyInterceptor}.
 * 고객사·법인은 키에서만 정하고 요청으로 받지 않는다. 문서: GET /open-api/v1/openapi.json(springdoc 자동 생성).
 */
@RestController
@RequestMapping("/open-api/v1")
@SecurityRequirement(name = OpenApiDocConfig.SCHEME)
public class OpenApiV1Controller {

    private final OpenApiQueryService query;

    public OpenApiV1Controller(OpenApiQueryService query) {
        this.query = query;
    }

    @Operation(summary = "사원 목록", description = "키 법인의 사원 기본 정보. 주민번호·연락처·주소·생년월일은 내주지 않는다. 범위 EMPLOYEE_READ")
    @RequiresScope(ApiKeyScope.EMPLOYEE_READ)
    @RequiresModule(TenantModules.HR)
    @GetMapping("/employees")
    public Page<EmployeeItem> employees(
            @Parameter(description = "이 시각 뒤에 바뀐 사원만(ISO-8601, 예: 2026-12-01T00:00:00+09:00)")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime updatedSince,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + OpenApiQueryService.DEFAULT_SIZE) int size, HttpServletRequest req) {
        return counted(req, query.employees(principal(req), updatedSince, page, size));
    }

    @Operation(summary = "부서 목록", description = "키 법인의 부서(오늘 기준 이름·상위 부서, 폐지 부서 포함). 범위 ORG_READ")
    @RequiresScope(ApiKeyScope.ORG_READ)
    @RequiresModule(TenantModules.HR)
    @GetMapping("/departments")
    public Page<DepartmentItem> departments(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime updatedSince,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + OpenApiQueryService.DEFAULT_SIZE) int size, HttpServletRequest req) {
        return counted(req, query.departments(principal(req), updatedSince, page, size));
    }

    @Operation(summary = "월 근태 집계", description = "사원별 한 달 근로시간 합계(분). 근태 모듈을 끈 고객사는 403. 범위 ATTENDANCE_READ")
    @RequiresScope(ApiKeyScope.ATTENDANCE_READ)
    @RequiresModule(TenantModules.ATTENDANCE)
    @GetMapping("/attendance/monthly")
    public Page<AttendanceMonthItem> attendanceMonthly(
            @Parameter(description = "집계 달(YYYY-MM)", required = true) @RequestParam String month,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime updatedSince,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + OpenApiQueryService.DEFAULT_SIZE) int size, HttpServletRequest req) {
        return counted(req, query.attendanceMonthly(principal(req), month, updatedSince, page, size));
    }

    private static ApiKeyPrincipal principal(HttpServletRequest req) {
        if (!(req.getAttribute(OpenApiKeyInterceptor.ATTR) instanceof ApiKeyPrincipal p)) {
            // 키 검사를 거치지 않은 요청이면 설정 오류다. 열어 주지 않는다.
            throw new IllegalStateException("API 키 검사를 거치지 않은 요청입니다");
        }
        return p;
    }

    private static <T> Page<T> counted(HttpServletRequest req, Page<T> page) {
        req.setAttribute(OpenApiKeyInterceptor.ROW_COUNT_ATTR, page.items().size());
        return page;
    }

    @ExceptionHandler(BadQueryException.class)
    ResponseEntity<Map<String, String>> bad(BadQueryException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MethodArgumentNotValidException.class,
        org.springframework.web.bind.MissingServletRequestParameterException.class})
    ResponseEntity<Map<String, String>> badParam(Exception e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 값 형식이 올바르지 않아요"));
    }
}
