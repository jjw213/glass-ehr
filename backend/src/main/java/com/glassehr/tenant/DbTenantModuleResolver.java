package com.glassehr.tenant;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * tenant_module(V054)에서 켜진 모듈을 읽는다. 켜진 것 = enabled 'Y' 이고 started_at ≤ 오늘 ≤ ends_at(없으면 끝 없음).
 * 행이 없으면 꺼진 것. 필수 모듈은 행과 상관없이 켠 것으로 본다(끌 수 없다, docs/saas-design.md 2.4).
 * tenant_module 은 고객사 단위 테이블이라 법인 조건이 없다(saas-design.md 2.1).
 * <p>읽기 전용(#428): 마지막으로 켜져 있던 날 다음 날부터 모듈 정책 {@code READONLY_DAYS}일 동안 조회만 된다. 기간이 끝나면
 * 꺼짐. 데이터는 어느 단계에서도 지우지 않는다(다시 켜면 그대로). 예외: 모듈 정책 민감정보 '삭제'면 읽기 전용이 끝난 뒤
 * 안내 7일을 거쳐 {@link SensitiveFields} 칸만 지운다(#432, ops.SensitivePurgeJob).
 */
@Component
public class DbTenantModuleResolver implements TenantModuleResolver {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JdbcTemplate jdbc;
    private final ModulePolicies policies;

    public DbTenantModuleResolver(JdbcTemplate jdbc) {
        this(jdbc, new ModulePolicies(jdbc));
    }

    @Autowired
    public DbTenantModuleResolver(JdbcTemplate jdbc, ModulePolicies policies) {
        this.jdbc = jdbc;
        this.policies = policies;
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

    @Override
    public Map<String, LocalDate> readOnlyModules(String tenantId) {
        return readOnlyModules(tenantId, LocalDate.now(SEOUL));
    }

    /** 그날 읽기 전용인 모듈 → 읽기 전용 마지막 날({@link TenantModules#ALL} 순서). 필수 모듈은 해지되지 않아 없다. */
    public Map<String, LocalDate> readOnlyModules(String tenantId, LocalDate date) {
        if (tenantId == null) {
            return Map.of();
        }
        record Row(boolean enabled, LocalDate startedAt, LocalDate endsAt, LocalDate disabledOn) {
        }
        Map<String, Row> rows = new LinkedHashMap<>();
        jdbc.query("SELECT module_id, enabled, started_at, ends_at, disabled_on FROM tenant_module WHERE tenant_id = ?",
                rs -> {
                    rows.put(rs.getString("module_id"), new Row("Y".equals(rs.getString("enabled")),
                            day(rs.getDate("started_at")), day(rs.getDate("ends_at")), day(rs.getDate("disabled_on"))));
                }, tenantId);
        Map<String, LocalDate> out = new LinkedHashMap<>();
        for (String m : TenantModules.ALL) {
            Row r = rows.get(m);
            if (r == null || TenantModules.isRequired(m)) {
                continue;
            }
            LocalDate lastOn = lastOnDay(r.enabled(), r.startedAt(), r.endsAt(), r.disabledOn());
            if (lastOn == null || !date.isAfter(lastOn)) {
                continue; // 끝난 적이 없거나 아직 켜져 있는(또는 시작 전) 모듈 — 정책을 읽을 필요가 없다
            }
            LocalDate until = readOnlyUntil(lastOn, policies.policy(tenantId, m).readOnlyDays(), date);
            if (until != null) {
                out.put(m, until);
            }
        }
        return out;
    }

    /**
     * 그날 이미 꺼진(마지막 켜진 날이 지난) 모듈의 읽기 전용 마지막 날 = 마지막 켜진 날 + 기간(0일이면 마지막 켜진 날).
     * 아직 켜져 있거나, 끈 날을 모르거나, 필수 모듈이면 null. 읽기 전용 기간 중이어도 돌려준다(#432 민감정보 삭제 안내).
     */
    public LocalDate readOnlyEnd(String tenantId, String moduleId, LocalDate date) {
        if (tenantId == null || TenantModules.isRequired(moduleId)) {
            return null;
        }
        List<LocalDate> lastOn = jdbc.query("SELECT enabled, started_at, ends_at, disabled_on FROM tenant_module"
                + " WHERE tenant_id = ? AND module_id = ?", (rs, i) -> lastOnDay("Y".equals(rs.getString("enabled")),
                        day(rs.getDate("started_at")), day(rs.getDate("ends_at")), day(rs.getDate("disabled_on"))),
                tenantId, moduleId);
        if (lastOn.isEmpty() || lastOn.get(0) == null || !date.isAfter(lastOn.get(0))) {
            return null;
        }
        return lastOn.get(0).plusDays(Math.max(0, policies.policy(tenantId, moduleId).readOnlyDays()));
    }

    @Override
    public LocalDate lastOnDay(String tenantId, String moduleId) {
        if (tenantId == null || TenantModules.isRequired(moduleId)) {
            return null;
        }
        List<LocalDate> lastOn = jdbc.query("SELECT enabled, started_at, ends_at, disabled_on FROM tenant_module"
                + " WHERE tenant_id = ? AND module_id = ?", (rs, i) -> lastOnDay("Y".equals(rs.getString("enabled")),
                        day(rs.getDate("started_at")), day(rs.getDate("ends_at")), day(rs.getDate("disabled_on"))),
                tenantId, moduleId);
        return lastOn.isEmpty() ? null : lastOn.get(0);
    }

    @Override
    public List<ModuleGap> gaps(String tenantId, String moduleId) {
        if (tenantId == null) {
            return List.of();
        }
        return jdbc.query("SELECT off_from, off_to FROM tenant_module_gap WHERE tenant_id = ? AND module_id = ?"
                + " ORDER BY off_from", (rs, i) -> new ModuleGap(day(rs.getDate(1)), day(rs.getDate(2))),
                tenantId, moduleId);
    }

    /**
     * 마지막으로 켜져 있던 날. 없으면 null(한 번도 켜진 적 없음·끝이 없음·끈 날을 모름).
     * <ul>
     *   <li>enabled 'Y' + 종료일: 종료일(그날까지 켜짐)</li>
     *   <li>enabled 'N'(운영자가 바로 끔): 끈 날(disabled_on) 전날 — 끈 날부터 읽기 전용. 종료일이 더 이르면 종료일.
     *       끈 날이 없는 옛 행(V129 전)은 null — 지금처럼 바로 꺼짐</li>
     *   <li>시작일이 마지막 날보다 늦으면(켜지기 전에 끝남) null</li>
     * </ul>
     */
    public static LocalDate lastOnDay(boolean enabled, LocalDate startedAt, LocalDate endsAt, LocalDate disabledOn) {
        LocalDate last;
        if (enabled) {
            last = endsAt;
        } else if (disabledOn == null) {
            return null;
        } else {
            LocalDate dayBefore = disabledOn.minusDays(1);
            last = endsAt != null && endsAt.isBefore(dayBefore) ? endsAt : dayBefore;
        }
        if (last == null || startedAt == null || startedAt.isAfter(last)) {
            return null;
        }
        return last;
    }

    /**
     * 읽기 전용 마지막 날 = 마지막 켜진 날 + 기간(일). 그날(date)이 lastOn 다음 날 ~ 마지막 날 안이면 그 날짜, 아니면 null.
     * 기간 0일 이하면 늘 null(읽기 전용 없이 바로 꺼짐 — #428 전과 같다).
     */
    static LocalDate readOnlyUntil(LocalDate lastOn, int days, LocalDate date) {
        if (days <= 0 || !date.isAfter(lastOn)) {
            return null;
        }
        LocalDate until = lastOn.plusDays(days);
        return date.isAfter(until) ? null : until;
    }

    private static LocalDate day(Date d) {
        return d == null ? null : d.toLocalDate();
    }

    @Override
    public Set<String> enabledOptions(String tenantId) {
        return enabledOptions(tenantId, LocalDate.now(SEOUL));
    }

    /**
     * 그날 켜진 옵션(#283). tenant_module_option(V088) 행이 enabled 'Y' 이고 기간 안이며, 부모 모듈도 그날 켜져 있어야 한다
     * (부모 모듈이 꺼지거나 기간이 끝나면 옵션도 꺼진 것). 부모가 읽기 전용이어도 옵션은 꺼진 것이다(#428).
     */
    public Set<String> enabledOptions(String tenantId, LocalDate date) {
        if (tenantId == null) {
            return Set.of();
        }
        Date d = Date.valueOf(date);
        Set<String> rows = new HashSet<>(jdbc.queryForList("SELECT option_key FROM tenant_module_option WHERE tenant_id = ?"
                + " AND enabled = 'Y' AND started_at <= ? AND (ends_at IS NULL OR ends_at >= ?)", String.class, tenantId, d, d));
        if (rows.isEmpty()) {
            return Set.of();
        }
        Set<String> parents = enabledModules(tenantId, date);
        Set<String> out = new LinkedHashSet<>();
        for (String o : TenantModuleOptions.ALL) {
            if (rows.contains(o) && parents.contains(TenantModuleOptions.moduleOf(o))) {
                out.add(o);
            }
        }
        return out;
    }
}
