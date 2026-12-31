package com.glassehr.tenant;

import java.util.List;

/**
 * 읽기 전용 기간이 끝난 뒤 모듈 정책이 '삭제'(V127 SENSITIVE_AFTER_READONLY = DELETE)일 때 지우는 민감정보 칸 목록(#432).
 * 지우는 칸은 <b>이 목록 한 곳</b>에만 둔다. 새 모듈이 민감정보를 가지면 여기에 한 줄을 더한다(삭제 배치는 표 이름으로 지운다).
 * 표에는 법인 열 {@code enter_cd} 가 있어야 하고, 고객사의 모든 법인 행을 지운다.
 * <p>
 * <b>지우지 않는 것</b>(이 목록에 넣지 않는다): 급여대장·임금명세서의 금액, 임금 이력(pay_emp_wage)·고정 수당·보험 기준 등
 * 임금 계산의 기초, 근로자 명부, 근로계약서 — 근로기준법 제42조(계약 서류 3년 보존)와 같은 법 시행령의 보존 대상 서류다.
 * 시행령 조문 원문은 2026-12-25 law.go.kr 본문 열람에 실패해 이 목록에는 이슈 #432 가 정한 지급 계좌만 둔다
 * (계좌번호는 보존 대상 서류가 아니라 지급 수단 정보로 보고, 저장소 주인이 정책 '삭제'로 지우도록 정했다).
 * 값은 로그·감사 기록에 남기지 않고 칸 종류별 건수만 남긴다.
 *
 * @param moduleId 모듈({@link TenantModules})
 * @param kind     감사 기록에 남기는 칸 종류 이름(건수 집계 키)
 * @param table    지울 표(행째 지운다)
 * @param label    안내 문구에 보이는 이름
 */
public record SensitiveFields(String moduleId, String kind, String table, String label) {

    /** 지우는 칸 전체. 순서 = 지우는 순서(외래키가 생기면 자식 표를 먼저 적는다). */
    public static final List<SensitiveFields> ALL = List.of(
            // 급여 지급 계좌(#415 V130): 은행·계좌번호 암호문(account_no_enc)·가린 번호·예금주를 행째 지운다.
            new SensitiveFields(TenantModules.PAYROLL, "PAY_ACCOUNT", "pay_emp_account", "급여 지급 계좌"),
            new SensitiveFields(TenantModules.PAYROLL, "PAY_ACCOUNT", "pay_transfer_account", "은행 이체 계좌"));

    /** 모듈의 지우는 칸. 없으면 빈 목록(그 모듈은 정책이 '삭제'여도 할 일이 없다). */
    public static List<SensitiveFields> of(String moduleId) {
        return ALL.stream().filter(f -> f.moduleId().equals(moduleId)).toList();
    }

    /** 지울 칸이 있는 모듈({@link #ALL} 순서, 중복 없음). */
    public static List<String> modules() {
        return ALL.stream().map(SensitiveFields::moduleId).distinct().toList();
    }
}
