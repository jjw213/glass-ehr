package com.glassehr.attendance;

import com.glassehr.approval.ApprovalException;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalScopeException;
import com.glassehr.tenant.EnterSettingMissingException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 근태 API 오류를 {"error": "...", "violations": [...]} 형식으로 돌려준다. */
@RestControllerAdvice(assignableTypes = {WorkPatternController.class, HolidayController.class,
        LaborAgreementController.class, PunchController.class, FlexibleWorkController.class,
        CorrectionController.class, LeaveController.class, AttendanceMonthCloseController.class,
        AnnualLeavePromotionController.class, LeavePromoSettingController.class, LeavePromoRefusalController.class, LeaveGrantController.class,
        AttendanceRecordPolicyController.class, WorkHoursController.class, MobileGpsController.class,
        WorkSummaryOverrideController.class, AnnualLeaveLedgerController.class, PunchLogController.class})
public class AttendanceErrorHandler {

    /** 근무 집계 수정 가져오기 확정 거부(#315): 422 + 행별 오류(미리보기와 같은 형식). */
    @ExceptionHandler(com.glassehr.dataimport.DataImportService.NotConfirmableException.class)
    ResponseEntity<Map<String, Object>> notConfirmable(
            com.glassehr.dataimport.DataImportService.NotConfirmableException e) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(Map.of("error", e.getMessage(), "preview", e.preview()));
    }

    /** 가져오기 확정 중 엇갈림·되돌리기 거부(#315). */
    @ExceptionHandler(com.glassehr.dataimport.DataImportException.class)
    ResponseEntity<Map<String, Object>> dataImport(com.glassehr.dataimport.DataImportException e) {
        return body(e.status(), e.getMessage(), List.of());
    }

    /** 가져오기에서 파일(file) 칸을 빠뜨린 요청. */
    @ExceptionHandler({org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.multipart.MultipartException.class})
    ResponseEntity<Map<String, Object>> missingFile(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "올릴 파일(file)을 선택해 주세요", List.of());
    }

    @ExceptionHandler(AttendanceException.class)
    ResponseEntity<Map<String, Object>> attendance(AttendanceException e) {
        return body(e.status(), e.getMessage(), WorkPatternDtos.ViolationView.of(e.violations()));
    }

    /** 정정 요청을 결재로 올릴 때·직권 정정 재계산 때의 오류(#32, 결재선 미설정 422 등). */
    @ExceptionHandler(ApprovalException.class)
    ResponseEntity<Map<String, Object>> approval(ApprovalException e) {
        return body(e.status(), e.getMessage(), List.of());
    }

    /** 법령 기준값이 아직 입력되지 않았거나 겹치면 저장할 수 없다(기본값으로 검사하지 않음). */
    @ExceptionHandler(LegalRateException.class)
    ResponseEntity<Map<String, Object>> legalRate(LegalRateException e) {
        return body(HttpStatus.CONFLICT, "법령 기준값(" + e.itemCode() + ", " + e.asOfDate()
                + " 적용)을 찾지 못해 검사할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요", List.of());
    }

    /** 규모별 법령 적용 기준(legal_scope)이 없거나 겹치면 판정할 수 없다(기본값으로 판정하지 않음, #171). */
    @ExceptionHandler(LegalScopeException.class)
    ResponseEntity<Map<String, Object>> legalScope(LegalScopeException e) {
        return body(HttpStatus.CONFLICT, "규모별 법령 적용 기준(" + e.key() + ", " + e.asOfDate()
                + " 적용)을 찾지 못해 판정할 수 없어요. 관리자에게 기준 입력을 요청해 주세요", List.of());
    }

    /** 법인 상시근로자 수가 그 날짜에 등록되어 있지 않으면 규모별 판정을 하지 않는다(#171). */
    @ExceptionHandler(EnterSettingMissingException.class)
    ResponseEntity<Map<String, Object>> settingMissing(EnterSettingMissingException e) {
        return body(HttpStatus.CONFLICT, e.getMessage(), List.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getDefaultMessage())
                .filter(m -> m != null && !m.isBlank())
                .sorted()
                .findFirst()
                .orElse("입력값을 확인해 주세요");
        return body(HttpStatus.BAD_REQUEST, msg, List.of());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, Object>> unreadable(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요(날짜는 YYYY-MM-DD)", List.of());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String, Object>> integrity(DataIntegrityViolationException e) {
        return body(HttpStatus.CONFLICT, "다른 변경과 충돌했어요. 목록을 새로 불러온 뒤 다시 시도해 주세요", List.of());
    }

    private static ResponseEntity<Map<String, Object>> body(HttpStatus status, String msg,
            List<WorkPatternDtos.ViolationView> violations) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", msg);
        if (!violations.isEmpty()) {
            m.put("violations", violations);
        }
        return ResponseEntity.status(status).body(m);
    }
}
