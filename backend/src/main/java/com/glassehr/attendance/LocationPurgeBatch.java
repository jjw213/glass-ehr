package com.glassehr.attendance;

import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

/**
 * 위치정보 파기(#73). 매일 서울 시각 01:10(설정 {@code glassehr.location-purge.batch-cron})에
 * 보관 기한이 지난 출퇴근 좌표 원문과 퇴직 후 보관 기간이 지난 위치정보 동의 이력을 지운다(개인정보 보호법 제21조 제1항:
 * 보유기간 경과 시 지체 없이 파기). 보관 기간은 회사 설정(사람 답변 2026-12-12). 로그에는 건수만 남긴다(좌표 없음).
 * {@code glassehr.location-purge.batch-enabled=false}면 켜지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.location-purge.batch-enabled", havingValue = "true", matchIfMissing = true)
public class LocationPurgeBatch {

    private static final Logger log = LoggerFactory.getLogger(LocationPurgeBatch.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final MobileGpsStore store;

    public LocationPurgeBatch(MobileGpsStore store) {
        this.store = store;
    }

    @Scheduled(cron = "${glassehr.location-purge.batch-cron:0 10 1 * * *}", zone = "Asia/Seoul")
    @Transactional
    public void run() {
        purge(LocalDate.now(SEOUL));
    }

    void purge(LocalDate today) {
        int coords = store.purgeLocations(today);
        int consents = store.purgeConsents(today, MobileGpsService.DEFAULT_CONSENT_RETENTION_YEARS);
        log.info("위치정보 파기 완료({}): 좌표 {}건, 동의 이력 {}건", today, coords, consents);
    }
}
