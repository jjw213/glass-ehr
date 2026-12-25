package com.glassehr.attendance;

import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 근무 집계 자동 배치 깨우기(#313). 몇 분마다({@code glassehr.work-summary-batch.poll-ms}, 기본 5분) 사용 중인 법인마다
 * 설정을 보고 아직 안 돈 시각 슬롯만 {@link WorkSummaryBatchService#runDue}로 실행한다. 한 법인 실패로 나머지를 멈추지
 * 않는다. {@code glassehr.work-summary-batch.enabled=false}면 끈다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.work-summary-batch.enabled", havingValue = "true", matchIfMissing = true)
public class WorkSummaryBatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(WorkSummaryBatchScheduler.class);

    private final EnterCompanyRepository enters;
    private final WorkSummaryBatchService batch;

    private LocalDateTime lastPoll;

    public WorkSummaryBatchScheduler(EnterCompanyRepository enters, WorkSummaryBatchService batch) {
        this.enters = enters;
        this.batch = batch;
    }

    private ModuleWindow window;

    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    @Scheduled(fixedDelayString = "${glassehr.work-summary-batch.poll-ms:300000}",
            initialDelayString = "${glassehr.work-summary-batch.initial-delay-ms:60000}")
    public void tick() {
        LocalDateTime now = batch.now();
        var active = enters.findByActiveTrueOrderByEnterCdAsc();
        LocalDateTime previous = lastPoll;
        lastPoll = now;
        for (EnterCompany e : active) {
            // 근태를 쓰지 않는(해지 뒤 읽기 전용 포함, #430) 고객사는 종료일 뒤 날을 새로 집계하지 않는다. 다만 종료일까지의
            // 집계는 저장해 둔다 — 그래야 마지막 달 마감 전에 담당자 수정(저장된 집계 행 필요)으로 타각 누락을 고칠 수 있다.
            LocalDate lastTarget = null;
            if (window != null && !window.enabled(e.getEnterCd(), TenantModules.ATTENDANCE)) {
                lastTarget = window.lastOnDay(e.getEnterCd(), TenantModules.ATTENDANCE);
                if (lastTarget == null) {
                    continue;
                }
            }
            try {
                if (lastTarget == null) {
                    batch.runDue(e.getEnterCd(), previous, now);
                } else {
                    batch.runDue(e.getEnterCd(), previous, now, lastTarget);
                }
            } catch (RuntimeException ex) {
                log.warn("근무 집계 배치 확인 실패 enterCd={}: {} {}", e.getEnterCd(), ex.getClass().getSimpleName(),
                        ex.getMessage());
            }
        }
    }
}
