package com.glassehr.attendance;

import com.glassehr.tenant.ModulePendingWork;
import com.glassehr.tenant.TenantModules;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 근태 모듈의 진행 중 작업(#429): 마감 안 된 근태 월 수(법인·귀속월 단위).
 * 근태 집계(attendance_daily_summary)가 오늘까지 있는 월과 근태 월 단계 행(work_period)이 있는 월 중 단계가
 * CLOSED(WorkPeriodKind.ATTENDANCE_MONTH 마감)가 아닌 것을 센다. 행이 없는 월은 OPEN 이다(V077).
 */
@Component
public class AttendancePendingWork implements ModulePendingWork {

    static final String OPEN_MONTHS = "ATTENDANCE_OPEN_MONTHS";

    private final JdbcTemplate jdbc;

    public AttendancePendingWork(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String moduleId() {
        return TenantModules.ATTENDANCE;
    }

    @Override
    public List<Item> pending(String tenantId, LocalDate today) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM ("
                // 집계 행의 법인(s.enter_cd)으로 고객사를 가린다. emp_id 만으로 사원을 조인하면 다른 법인에 같은
                // emp_id 가 있을 때 그 법인 집계까지 섞인다(V036 이후 사원 키는 (enter_cd, emp_id)).
                + " SELECT s.enter_cd, TO_CHAR(s.work_date, 'YYYYMM') AS m FROM attendance_daily_summary s"
                + "   JOIN enter_company c ON c.enter_cd = s.enter_cd"
                + "   WHERE c.tenant_id = ? AND s.work_date <= ?"
                + " UNION"
                + " SELECT w.enter_cd, TO_CHAR(w.period_month) FROM work_period w"
                + "   JOIN enter_company c ON c.enter_cd = w.enter_cd"
                + "   WHERE c.tenant_id = ? AND w.period_kind = 'ATTENDANCE_MONTH'"
                + ") x WHERE NOT EXISTS (SELECT 1 FROM work_period p WHERE p.enter_cd = x.enter_cd"
                + "   AND p.period_kind = 'ATTENDANCE_MONTH' AND p.period_month = x.m AND p.stage = 'CLOSED')",
                Long.class, tenantId, Date.valueOf(today), tenantId);
        return List.of(new Item(OPEN_MONTHS, "마감 안 된 근태 월", n == null ? 0 : n));
    }
}
