package com.glassehr.workperiod;

import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 근태 마감 기간 자동 진행(#220). 매일 서울 시각 01:10(설정 {@code glassehr.work-period.schedule-cron})에
 * {@link WorkPeriodScheduleService#runDue}를 부른다. {@code glassehr.work-period.schedule-enabled=false}면 켜지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.work-period.schedule-enabled", havingValue = "true", matchIfMissing = true)
public class WorkPeriodScheduleBatch {

    private static final Logger log = LoggerFactory.getLogger(WorkPeriodScheduleBatch.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final WorkPeriodScheduleService service;

    public WorkPeriodScheduleBatch(WorkPeriodScheduleService service) {
        this.service = service;
    }

    @Scheduled(cron = "${glassehr.work-period.schedule-cron:0 10 1 * * *}", zone = "Asia/Seoul")
    public void run() {
        LocalDate today = LocalDate.now(SEOUL);
        WorkPeriodScheduleService.RunResult r = service.runDue(today);
        log.info("근태 월 자동 진행 완료({}): 진행 {}건, 거부 {}건", today, r.advanced(), r.refused());
    }
}
