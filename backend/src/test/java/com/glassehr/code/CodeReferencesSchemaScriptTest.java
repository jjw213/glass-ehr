package com.glassehr.code;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * 공통코드 참조 목록({@link CodeReferences}) 누락 검사(#140, Oracle 없이).
 * 모든 마이그레이션의 CREATE TABLE·ALTER TABLE ADD 에서 *_code 컬럼을 모아, 참조 목록이나
 * 공통코드가 아닌 컬럼 목록({@link #NOT_COMMON_CODE}) 중 한 곳에 있는지 본다.
 * 새 *_code 컬럼을 만들고 둘 중 어디에도 적지 않으면 실패한다 → 공통코드를 참조하면 CodeReferences 에 추가한다.
 */
class CodeReferencesSchemaScriptTest {

    /** 공통코드(common_code)가 아닌 *_code 컬럼(table.column)과 이유. */
    static final Set<String> NOT_COMMON_CODE = Set.of(
            // 공통코드 자신·법인·조직·사업장 키
            "common_code_group.group_code", "common_code.group_code",
            // 휴가 종류 상세 설정의 코드 FK 일부(항상 'LEAVE_TYPE', V041). 사용처가 아니라 코드 자신의 속성이다
            "attendance_leave_type.group_code",
            // 근태 구분 속성의 코드 FK 일부(항상 'ATTENDANCE_TYPE', V116, #373)
            "attendance_type_detail.group_code",
            // 근로자 유형(V044, #158): 법이 정한 분류(근로기준법 제2조 제1항 제9호·제18조 제3항)를 서버가 계산. CHECK 고정 3값
            "work_pattern.worker_type_code",
            "org_dept.dept_code", "biz_site.site_code", "emp_no_seq.site_code", "employee.site_code",
            "worker_rep_agreement.scope_site_code",
            // 휴대폰 GPS 출퇴근 판정에 쓴 사업장·사업장 기준점(V095, #73): 사업장 키
            "attendance_punch.site_code", "work_site_geofence.site_code",
            // 법령 기준값 항목(legal_rate_item, 전 법인 공통)
            "legal_rate_item.item_code", "legal_rate.item_code",
            // 회사 임시 기준값(V152): 법령 기준값 항목 코드(legal_rate_item 에 아직 없을 수도 있어 FK 없음)
            "pay_rate_override.item_code",
            // 비과세 종류 사전(V124, 법령 데이터)과 그 한도 legal_rate 항목, 급여항목 코드(pay_item, 법인이 정하는 항목 키)
            "payroll_nontax_kind.kind_code", "payroll_nontax_kind.limit_item_code", "pay_item.item_code",
            // 사원별 고정 수당(V130, #415): 급여항목 pay_item 코드
            "pay_emp_fixed_item.item_code",
            // 사업장별 산재보험료율(V146): 사업장 코드(biz_site)와 근로복지공단 사업종류 코드(회사 입력 문자, 공통코드 아님)
            "pay_accident_rate.site_code", "pay_accident_rate.industry_code",
            // 코스트센터(V148): 법인이 정하는 코스트센터 코드와 부서 이력의 사업장·코스트센터
            "cost_center.cc_code", "org_dept_hist.site_code", "org_dept_hist.cost_center_code",
            // 상여 지급 규칙(V150): 급여항목 pay_item 코드
            "pay_bonus_rule.item_code",
            // 휴직 종류별 급여 지급률(V172, #571): 급여항목 pay_item 코드
            "pay_leave_rate.item_code",
            // 급여 계산 결과(V135, #417): 급여항목 pay_item 코드와 계산 경고 종류(코드 상수)
            "pay_result_item.item_code", "pay_result_warning.item_code", "pay_result_warning.warn_code",
            // 급여 계산 공제 항목 결과(V151): 급여항목 pay_item 코드
            "pay_result_deduct.item_code",
            // 차수 금액 조정(V169): 급여항목 pay_item 코드 또는 INCOME_TAX·LOCAL_TAX(코드 상수)
            "pay_run_adjust.item_code",
            // 지급자 매핑(V171, #554): biz_site 사업장 코드(외래키, 공통코드 아님)
            "pay_payer_map.site_code",
            // 원천징수이행상황신고서·반기 승인(V173, #555): biz_site 사업장 코드(외래키, 공통코드 아님)
            "pay_wht_cycle.site_code", "pay_wht_report.site_code",
            // 간이지급명세서 지급 건 사본(V175, #556): 확정본에서 복사한 사업장 코드(참조 아님)
            "pay_sps_stmt_src.site_code",
            // 서식 출력 이력(V179, #557): 서식 판본 코드(코드 상수 FormEdition, 공통코드 아님)
            "pay_form_print.edition_code", "pay_form_print_log.edition_code",
            // 급여대장 확정본(V152, #420): 확정 순간 값을 복사한 사업장 코드·급여항목 코드(참조 아님, 마스터가 바뀌어도 그대로)
            "pay_ledger_emp.site_code", "pay_ledger_line.item_code",
            // 급여대장 확정본 직급(V181, #516): 확정 순간 직급 코드·이름을 복사(인건비 통계의 귀속월 당시 직급, 참조 아님)
            "pay_ledger_emp.job_grade_code",
            // 외부 급여 결과(V155, #423): 외부 파일의 항목 열 이름과 급여항목·급여대장 시스템 공제 코드(SYS.*)
            "pay_ext_item_map.ext_code", "pay_ext_item_map.item_code", "pay_ext_row.item_code",
            // 임금 인상 소급(V167, #511): 소급분 원장 항목과 원래 지급 항목 — 급여항목 pay_item 코드
            "pay_retro_setting.taxable_item_code", "pay_retro_setting.nontax_item_code", "pay_retro_item.item_code",
            // 급·상여 전표(V180, #515): 급여대장 항목 코드(SYS.* 포함), 고객사가 입력하는 계정과목·거래처 코드,
            // 생성 당시 복사한 사업장·코스트센터 코드(참조 아님)
            "pay_journal_rule.item_code", "pay_journal_setting.vendor_code", "pay_journal.vendor_code",
            "pay_journal_line.account_code", "pay_journal_line.item_code", "pay_journal_line.unit_code",
            // 계정 자동 차단 이유(V136, #445): 시스템 고정값 BEFORE_HIRE·RETIRED
            "app_user.auto_block_code",
            // 역할·권한(app_role·app_permission, 전 법인 공통)
            "app_role.role_code", "app_permission.perm_code", "app_role_permission.role_code",
            "app_role_permission.perm_code", "app_user_role.role_code",
            // 고객사별 역할(V063, #180)
            "tenant_role.role_code", "tenant_role_permission.role_code", "tenant_role_permission.perm_code",
            // 역할별 화면 권한(V098, #247): 고객사 역할 코드
            "role_screen_perm.role_code",
            // 고정 값 CHECK 로 거는 열거형(공통코드 아님)
            "rrn_access_log.purpose_code", "privacy_access_log.item_code", "privacy_access_log.action_code",
            "ops_audit_log.action_code",
            // 급여 입력 원장 항목(V085, #216): 서버 열거형(PayrollInputItem, 계산식 변수 이름과 같음)
            "payroll_input.item_code",
            // Open API 호출 기록(V065, #203): HTTP 상태 숫자와 고정 결과 열거형(CHECK)
            "tenant_api_call_log.status_code", "tenant_api_call_log.result_code",
            "employment_contract.wage_unit_code",
            // 경력증명서 발급 당시 근로계약 임금 단위 복사본(근로기준법 제39조, employment_contract 와 같은 열거형)
            "employment_certificate.wage_unit_code", "retirement_case.notice_exempt_code",
            "retirement_checklist_item.item_code", "login_access_log.event_code",
            "work_pattern.pattern_code", "flex_work_assign.job_code");

    private static final Pattern CREATE = Pattern.compile("(?is)^\\s*CREATE TABLE\\s+\"?(\\w+)\"?\\s*\\((.*)$");
    private static final Pattern ALTER_ADD = Pattern.compile("(?is)^\\s*ALTER TABLE\\s+(\\w+)\\s+ADD\\b(.*)$");
    private static final Pattern CODE_COLUMN =
            Pattern.compile("(?i)(?:^|[\\s(,])(\\w+_code)\\s+(?:VARCHAR2|CHAR|NVARCHAR2|NUMBER)\\b");

    /** 마이그레이션의 table.column(*_code). 주석 줄은 뺀다. */
    static Set<String> codeColumns() throws IOException {
        Set<String> out = new TreeSet<>();
        Resource[] rs = new PathMatchingResourcePatternResolver().getResources("classpath:db/oracle/V*.sql");
        for (Resource r : rs) {
            StringBuilder sb = new StringBuilder();
            for (String line : r.getContentAsString(StandardCharsets.UTF_8).split("\n")) {
                if (!line.strip().startsWith("--")) {
                    sb.append(line).append('\n');
                }
            }
            for (String stmt : sb.toString().split(";")) {
                Matcher m = CREATE.matcher(stmt);
                if (!m.find()) {
                    m = ALTER_ADD.matcher(stmt);
                    if (!m.find()) {
                        continue;
                    }
                }
                String table = m.group(1).toLowerCase(Locale.ROOT);
                Matcher c = CODE_COLUMN.matcher(m.group(2));
                while (c.find()) {
                    out.add(table + "." + c.group(1).toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    static Set<String> referenced() {
        Set<String> out = new TreeSet<>();
        CodeReferences.BY_GROUP.values().forEach(refs -> refs.forEach(
                ref -> ref.columns().forEach(col -> out.add(ref.table() + "." + col))));
        return out;
    }

    @Test
    void 마이그레이션의_code_컬럼은_참조_목록이나_공통코드_아님_목록에_있다() throws IOException {
        Set<String> missing = new TreeSet<>(codeColumns());
        missing.removeAll(referenced());
        missing.removeAll(NOT_COMMON_CODE);
        assertThat(missing).as("공통코드를 참조하면 CodeReferences 에, 아니면 NOT_COMMON_CODE 에 추가").isEmpty();
    }

    @Test
    void 참조_목록의_컬럼은_스키마에_있다() throws IOException {
        assertThat(codeColumns()).containsAll(referenced()).containsAll(NOT_COMMON_CODE);
    }

    @Test
    void 참조_목록은_로직이_쓰는_그룹을_모두_다룬다() {
        // 휴직 유형(V078, #115)은 시드 비교용 ALL 밖의 그룹이라 따로 더한다
        Set<String> groups = new TreeSet<>(CodeGroups.ALL);
        groups.add(CodeGroups.LEAVE_OF_ABSENCE_TYPE);
        // 휴가 종류(근태코드, #143)도 ALL 밖이다. 휴가 신청(V080, #34)이 참조한다
        groups.add(CodeGroups.LEAVE_TYPE);
        // 근태 구분(근태코드)도 ALL 밖이다. 근태 예외 신청(V103, #286)이 참조한다
        groups.add(CodeGroups.ATTENDANCE_TYPE);
        // 은행(V130, #415)도 ALL 밖이다(데모 코드는 시드로만 넣는다). 급여 지급 계좌가 참조한다
        groups.add(CodeGroups.PAY_BANK);
        assertThat(CodeReferences.BY_GROUP.keySet()).containsExactlyInAnyOrderElementsOf(groups);
        assertThat(CodeReferences.of(CodeGroups.JOB_GRADE)).extracting(CodeReferences.Ref::table)
                .containsExactly("employee", "hr_appointment", "pay_salary_table_amount", "pay_emp_wage");
        assertThat(CodeReferences.of("USER_MADE")).isEmpty();
    }
}
