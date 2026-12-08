package com.glassehr.workperiod;

import com.glassehr.auth.Permission;
import java.util.List;

/**
 * 기간 작업 종류와 고정 단계 목록(docs/common-parts-design.md 5.1). 고객사는 단계를 더하거나 순서를 바꾸지 않는다.
 * {@code lockStage} 이상이면 그 월 데이터가 잠긴다(5.2, {@link WorkPeriodGuard#requireOpen}).
 */
public enum WorkPeriodKind {

    /** 근태 월: OPEN(진행) → REVIEW(검토, 사원 확인 기간) → CLOSED(마감). CLOSED 부터 그 월 근태 기록 잠금. */
    ATTENDANCE_MONTH("근태 월", List.of("OPEN", "REVIEW", "CLOSED"), "CLOSED", Permission.ATTENDANCE_CLOSE,
            Permission.ATTENDANCE_CLOSE_REVERT),
    /** 급여 월: INPUT(원장 입력) → CALCULATED(계산) → CONFIRMED(확정) → PAID(지급). CONFIRMED 부터 잠금. */
    PAYROLL_MONTH("급여 월", List.of("INPUT", "CALCULATED", "CONFIRMED", "PAID"), "CONFIRMED", Permission.PAYROLL_CLOSE,
            Permission.PAYROLL_CLOSE_REVERT);

    private final String label;
    private final List<String> stages;
    private final String lockStage;
    private final Permission closePermission;
    private final Permission revertPermission;

    WorkPeriodKind(String label, List<String> stages, String lockStage, Permission closePermission,
            Permission revertPermission) {
        this.label = label;
        this.stages = stages;
        this.lockStage = lockStage;
        this.closePermission = closePermission;
        this.revertPermission = revertPermission;
    }

    public String label() {
        return label;
    }

    public List<String> stages() {
        return stages;
    }

    public String firstStage() {
        return stages.get(0);
    }

    public String lockStage() {
        return lockStage;
    }

    /** 단계 진행·수정 요청 처리 권한. */
    public Permission closePermission() {
        return closePermission;
    }

    /** 되돌리기 권한(설계 5.3: 별도 권한). */
    public Permission revertPermission() {
        return revertPermission;
    }

    /** 단계 순서. 모르는 단계는 -1. */
    public int indexOf(String stage) {
        return stages.indexOf(stage);
    }

    /** 이 단계면 그 월 데이터가 잠겼는가. */
    public boolean isLocked(String stage) {
        return indexOf(stage) >= indexOf(lockStage);
    }
}
