package com.glassehr.tenant;

import java.util.List;

/**
 * 모듈(대메뉴) 아래 하위 옵션 목록(#283). 키는 {@code 부모모듈.옵션} 형식이고 부모 모듈은 점 앞부분이다.
 * 값은 프론트 {@code frontend/src/nav.ts} 의 {@code MODULE_OPTIONS} 와 V183 {@code ck_tenant_module_option_key} 와 같다
 * (TenantModuleOptionsTest 가 셋이 같은지 본다). 부모 모듈이 꺼지면 옵션도 꺼진 것으로 본다(DbTenantModuleResolver).
 */
public final class TenantModuleOptions {

    /** 구조 시험용 옵션(화면 노출 없음). 첫 판매 옵션 attendance.mobile_app 은 앱 출시 때 더한다. */
    public static final String ATTENDANCE_DEMO_OPTION = "attendance.demo_option";

    public static final String BANK_TRANSFER = "payroll.bank_transfer";

    /** 원천세 신고(#554). 간이지급명세서와 따로 켠다(docs/withholding-design.md 4장). */
    public static final String WITHHOLDING_TAX = "payroll.withholding_tax";

    /** 근로소득 간이지급명세서(#554). */
    public static final String SIMPLE_PAY_STMT = "payroll.simple_pay_stmt";

    /** 연말정산(#563, docs/year-end-settlement-design.md 7장). */
    public static final String YEAR_END_SETTLEMENT = "payroll.year_end_settlement";

    /**
     * 신고 파일(#559). 홈택스 전자신고 파일은 해당 업무 옵션(원천세·간이지급명세서)과 이 옵션을 모두 요구한다
     * (docs/withholding-design.md 4장). 메서드의 {@code @RequiresModuleOption} 이 이 옵션을 보고, 업무 옵션은 컨트롤러가 다시 본다.
     */
    public static final String FILING_FILE = "payroll.filing_file";

    /** 모든 옵션. */
    public static final List<String> ALL = List.of(ATTENDANCE_DEMO_OPTION, BANK_TRANSFER, WITHHOLDING_TAX,
            SIMPLE_PAY_STMT, YEAR_END_SETTLEMENT, FILING_FILE);

    private TenantModuleOptions() {
    }

    /** 옵션이 속한 부모 모듈({@link TenantModules} 값). */
    public static String moduleOf(String optionKey) {
        int dot = optionKey.indexOf('.');
        if (dot <= 0) {
            throw new IllegalArgumentException("옵션 키는 '모듈.옵션' 형식이어야 해요: " + optionKey);
        }
        return optionKey.substring(0, dot);
    }
}
