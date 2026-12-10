package com.glassehr.setting;

import com.glassehr.code.CodeReferences.Ref;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 설정 대상 참조 목록(설정 종류 → 참조 테이블·ID 컬럼, docs/common-parts-design.md 7.3, #223).
 * 공통코드의 {@code CodeReferences}와 같은 방식이다. 설정 삭제·사용처 보기는 이 목록 한 곳만 본다.
 * 새 테이블이 설정 ID 를 참조하게 되면 여기에 추가한다. 마이그레이션에서 설정 테이블을 FK 로 참조하거나
 * 설정 ID 이름의 컬럼을 가진 테이블이 이 목록·설정의 일부 목록 어디에도 없으면 SettingReferencesSchemaScriptTest 가 실패한다.
 * 모든 테이블은 enter_cd 를 가진 법인별 테이블이다. 같은 법인 행만 센다.
 */
public final class SettingReferences {

    /** 근무유형(work_pattern.pattern_id). */
    public static final String WORK_PATTERN = "WORK_PATTERN";
    /** 휴가 발생 규칙(leave_grant_rule.rule_id). */
    public static final String LEAVE_GRANT_RULE = "LEAVE_GRANT_RULE";
    /** 신청서 양식(form_def.form_id). */
    public static final String FORM = "FORM";

    static final Map<String, List<Ref>> BY_KIND = Map.of(
            WORK_PATTERN, List.of(
                    new Ref("emp_work_pattern", "사원 근무유형 배정", List.of("pattern_id"), "valid_from", "적용 시작일"),
                    new Ref("attendance_daily_summary", "일별 근로시간 집계", List.of("pattern_id"), "work_date", "근무일"),
                    new Ref("family_leave_request", "육아기 근로시간 단축 신청", List.of("work_pattern_id"),
                            "start_date", "시작일"),
                    new Ref("work_policy", "근무 정책", List.of("pattern_id"), "created_at", "등록일", false)),
            LEAVE_GRANT_RULE, List.of(
                    new Ref("leave_ledger", "휴가 원장", List.of("rule_id"), "entry_date", "원장 일자")),
            FORM, List.of(
                    new Ref("form_request", "신청서", List.of("form_id"), "submitted_at", "제출일")));

    private SettingReferences() {
    }

    public static List<Ref> of(String kind) {
        return BY_KIND.getOrDefault(kind, List.of());
    }

    public static Optional<Ref> find(String kind, String table) {
        return of(kind).stream().filter(r -> r.table().equals(table)).findFirst();
    }
}
