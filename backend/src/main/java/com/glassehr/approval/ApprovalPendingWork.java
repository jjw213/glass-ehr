package com.glassehr.approval;

import com.glassehr.tenant.ModulePendingWork;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 결재 모듈의 진행 중 작업(#429): 결재 중(IN_PROGRESS) 문서 수. 제목·신청자는 읽지 않는다. */
@Component
public class ApprovalPendingWork implements ModulePendingWork {

    static final String IN_PROGRESS = "APPROVAL_IN_PROGRESS";

    private final JdbcTemplate jdbc;

    public ApprovalPendingWork(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String moduleId() {
        return TenantModules.APPROVAL;
    }

    @Override
    public List<Item> pending(String tenantId, LocalDate today) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM approval_doc d JOIN enter_company c ON c.enter_cd = d.enter_cd"
                + " WHERE c.tenant_id = ? AND d.status = 'IN_PROGRESS'", Long.class, tenantId);
        return List.of(new Item(IN_PROGRESS, "결재 중 문서", n == null ? 0 : n));
    }
}
