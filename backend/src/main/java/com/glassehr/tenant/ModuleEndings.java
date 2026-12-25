package com.glassehr.tenant;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 모듈 해지 예약(#429): 종료일이 정해진(아직 켜져 있는) 모듈과 읽기 전용 기간·진행 중 작업 건수.
 * 진행 중 작업은 각 모듈의 {@link ModulePendingWork} 구현에 묻는다(구현이 없는 모듈은 빈 목록).
 * 운영자 콘솔(해지 예약 확인)과 고객사 관리자 안내(/api/auth/me)가 함께 쓴다.
 */
@Service
public class ModuleEndings {

    /** 종료 예정 모듈 하나. readOnlyUntil = 읽기 전용 마지막 날(모듈 정책 READONLY_DAYS 가 0 이하면 null = 바로 꺼짐). */
    public record Ending(String moduleId, LocalDate endsAt, LocalDate readOnlyUntil, List<ModulePendingWork.Item> pending) {
    }

    private final JdbcTemplate jdbc;
    private final ModulePolicies policies;
    private final List<ModulePendingWork> works;

    public ModuleEndings(JdbcTemplate jdbc, ModulePolicies policies, List<ModulePendingWork> works) {
        this.jdbc = jdbc;
        this.policies = policies;
        this.works = List.copyOf(works);
    }

    /** 그 모듈의 진행 중 작업(모든 구현을 모음). */
    public List<ModulePendingWork.Item> pending(String tenantId, String moduleId, LocalDate today) {
        List<ModulePendingWork.Item> out = new ArrayList<>();
        for (ModulePendingWork w : works) {
            if (w.moduleId().equals(moduleId)) {
                out.addAll(w.pending(tenantId, today));
            }
        }
        return out;
    }

    /** 종료일 다음 날부터 READONLY_DAYS 일 동안 조회만(#428 DbTenantModuleResolver.readOnlyUntil 과 같은 계산). */
    public LocalDate readOnlyUntil(String tenantId, String moduleId, LocalDate endsAt) {
        int days = policies.policy(tenantId, moduleId).readOnlyDays();
        return days <= 0 ? null : endsAt.plusDays(days);
    }

    /**
     * 오늘 켜져 있고 종료일이 오늘 이후(오늘 포함)인 선택 모듈. {@link TenantModules#ALL} 순서.
     * 필수 모듈은 종료일을 둘 수 없다(V054 ck_tenant_module_required).
     */
    public List<Ending> scheduled(String tenantId, LocalDate today) {
        if (tenantId == null) {
            return List.of();
        }
        List<String[]> rows = jdbc.query("SELECT module_id, TO_CHAR(ends_at, 'YYYY-MM-DD') AS ends FROM tenant_module"
                + " WHERE tenant_id = ? AND enabled = 'Y' AND ends_at IS NOT NULL AND ends_at >= ? AND started_at <= ?",
                (rs, i) -> new String[] { rs.getString("module_id"), rs.getString("ends") }, tenantId,
                Date.valueOf(today), Date.valueOf(today));
        List<Ending> out = new ArrayList<>();
        for (String id : TenantModules.ALL) {
            if (TenantModules.isRequired(id)) {
                continue;
            }
            for (String[] r : rows) {
                if (r[0].equals(id)) {
                    LocalDate ends = LocalDate.parse(r[1]);
                    out.add(new Ending(id, ends, readOnlyUntil(tenantId, id, ends), pending(tenantId, id, today)));
                }
            }
        }
        return out;
    }
}
