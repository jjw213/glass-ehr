package com.glassehr.ops;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 해지 고객사 파기 작업(#181). 매일 한 번: 만료된 내보내기 파일을 지우고, 보관 기간이 지나고 내보내기를 내려받은
 * 고객사를 파기한다({@link TenantTerminationService#destroy}). 한 고객사가 실패해도 다른 고객사는 계속한다
 * (실패한 고객사는 트랜잭션이 되돌려져 다음 날 다시 시도한다).
 */
@Component
public class TenantDestroyJob {

    private static final Logger log = LoggerFactory.getLogger(TenantDestroyJob.class);

    private final TenantTerminationService service;
    private final Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));

    public TenantDestroyJob(TenantTerminationService service) {
        this.service = service;
    }

    @Scheduled(cron = "${glassehr.tenant-termination.destroy-cron:0 30 3 * * *}", zone = "Asia/Seoul")
    public void scheduled() {
        run(LocalDateTime.now(clock));
    }

    /** 파기한 고객사 수. */
    public int run(LocalDateTime now) {
        service.expireExportFiles(now);
        int done = 0;
        for (String tenantId : service.dueForDestruction(now)) {
            try {
                service.destroy(tenantId, now, OpsAudit.SYSTEM);
                done++;
                log.info("해지 고객사 데이터 파기: tenant={}", tenantId);
            } catch (RuntimeException e) {
                log.warn("해지 고객사 데이터 파기 실패: tenant={}, {}: {}", tenantId, e.getClass().getSimpleName(),
                        e.getMessage());
            }
        }
        return done;
    }
}
