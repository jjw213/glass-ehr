package com.glassehr.attendance;

import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    @Scheduled(fixedDelayString = "${glassehr.work-summary-batch.poll-ms:300000}",
            initialDelayString = "${glassehr.work-summary-batch.initial-delay-ms:60000}")
    public void tick() {
        LocalDateTime now = batch.now();
        var active = enters.findByActiveTrueOrderByEnterCdAsc();
        LocalDateTime previous = lastPoll;
        lastPoll = now;
        for (EnterCompany e : active) {
            try {
                batch.runDue(e.getEnterCd(), previous, now);
            } catch (RuntimeException ex) {
                log.warn("근무 집계 배치 확인 실패 enterCd={}: {} {}", e.getEnterCd(), ex.getClass().getSimpleName(),
                        ex.getMessage());
            }
        }
    }
}
