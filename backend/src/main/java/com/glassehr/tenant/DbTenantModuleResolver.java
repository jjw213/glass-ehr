package com.glassehr.tenant;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * tenant_module(V054)에서 켜진 모듈을 읽는다. 켜진 것 = enabled 'Y' 이고 started_at ≤ 오늘 ≤ ends_at(없으면 끝 없음).
 * 행이 없으면 꺼진 것. 필수 모듈은 행과 상관없이 켠 것으로 본다(끌 수 없다, docs/saas-design.md 2.4).
 * tenant_module 은 고객사 단위 테이블이라 법인 조건이 없다(saas-design.md 2.1).
 */
@Component
public class DbTenantModuleResolver implements TenantModuleResolver {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JdbcTemplate jdbc;

    public DbTenantModuleResolver(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> enabledModules(String tenantId) {
        return enabledModules(tenantId, LocalDate.now(SEOUL));
    }

    public Set<String> enabledModules(String tenantId, LocalDate date) {
        Set<String> on = new HashSet<>(TenantModules.REQUIRED);
        if (tenantId != null) {
            Date d = Date.valueOf(date);
            on.addAll(jdbc.queryForList("SELECT module_id FROM tenant_module WHERE tenant_id = ? AND enabled = 'Y'"
                    + " AND started_at <= ? AND (ends_at IS NULL OR ends_at >= ?)", String.class, tenantId, d, d));
        }
        Set<String> out = new LinkedHashSet<>();
        for (String m : TenantModules.ALL) {
            if (on.contains(m)) {
                out.add(m);
            }
        }
        return out;
    }
}
