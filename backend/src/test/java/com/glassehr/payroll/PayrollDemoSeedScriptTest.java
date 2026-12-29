package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** 급여 데모 시드(#415): 예시사원만 대상, 계좌(암호화 필요)·보험 기준 금액(법정 상하한)은 넣지 않는다. */
class PayrollDemoSeedScriptTest {

    @Test
    void 데모_시드는_가짜_대상만_쓰고_계좌와_법정_수치를_넣지_않는다() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/oracle/seed/payroll_demo_seed.sql"));
        assertThat(sql).doesNotContain("pay_emp_account").doesNotContain("base_amount");
        assertThat(sql).contains("'^예시사원[0-9][0-9]$'").contains("enter_cd = 'C001'");
        // 외부 급여 결과 매핑 예시(#423): 금액 없는 매핑만, 외부 결과 행(pay_ext_row)은 넣지 않는다.
        assertThat(sql).contains("INSERT INTO pay_ext_item_map").doesNotContain("pay_ext_row");
        assertThat(sql).doesNotContainPattern("\\d{6}-\\d{7}").doesNotContainPattern("01[016789]-?\\d{3,4}-?\\d{4}");
    }
}
