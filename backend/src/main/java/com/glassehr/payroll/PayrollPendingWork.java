package com.glassehr.payroll;

import com.glassehr.tenant.ModulePendingWork;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 급여 모듈의 진행 중 작업(#429): 확정·지급 안 된 급여 차수 수(pay_run, V131 #416). 단계가 지급(PAID)이 아닌
 * 차수(입력·계산·확정)를 센다. 금액·사원 정보는 읽지 않는다.
 */
@Component
public class PayrollPendingWork implements ModulePendingWork {

    static final String OPEN_RUNS = "PAYROLL_OPEN_RUNS";

    private final JdbcTemplate jdbc;

    public PayrollPendingWork(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String moduleId() {
        return TenantModules.PAYROLL;
    }

    @Override
    public List<Item> pending(String tenantId, LocalDate today) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_run r JOIN enter_company c ON c.enter_cd = r.enter_cd"
                + " WHERE c.tenant_id = ? AND r.stage <> 'PAID'", Long.class, tenantId);
        return List.of(new Item(OPEN_RUNS, "확정·지급 안 된 급여 차수", n == null ? 0 : n));
    }
}
