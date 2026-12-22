package com.glassehr.contract;

import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 근로계약서 전자 교부 미확인 재알림(#296). 매일 09:00(설정 {@code glassehr.contract-e-delivery-remind.cron})에
 * 활성 법인마다 {@link ContractEDeliveryService#remind}(3일 간격, 최대 횟수는 법인 설정)를 부른다.
 * 한 법인이 실패해도 나머지는 계속한다. {@code glassehr.contract-e-delivery-remind.enabled=false}면 끈다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.contract-e-delivery-remind.enabled", havingValue = "true",
        matchIfMissing = true)
public class ContractEDeliveryReminderBatch {

    private static final Logger log = LoggerFactory.getLogger(ContractEDeliveryReminderBatch.class);

    private final EnterCompanyRepository enters;
    private final ContractEDeliveryService service;
    private final Clock clock;

    @Autowired
    public ContractEDeliveryReminderBatch(EnterCompanyRepository enters, ContractEDeliveryService service) {
        this(enters, service, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    ContractEDeliveryReminderBatch(EnterCompanyRepository enters, ContractEDeliveryService service, Clock clock) {
        this.enters = enters;
        this.service = service;
        this.clock = clock;
    }

    @Scheduled(cron = "${glassehr.contract-e-delivery-remind.cron:0 0 9 * * *}", zone = "Asia/Seoul")
    public void run() {
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul"))).truncatedTo(ChronoUnit.MICROS);
        int sent = 0;
        for (EnterCompany e : enters.findByActiveTrueOrderByEnterCdAsc()) {
            try {
                sent += service.remind(e.getEnterCd(), now);
            } catch (RuntimeException ex) {
                // 개인정보 없이 법인·사유만 남긴다.
                log.warn("근로계약서 재알림 실패 enterCd={}: {} {}", e.getEnterCd(), ex.getClass().getSimpleName(),
                        ex.getMessage());
            }
        }
        log.info("근로계약서 미확인 재알림: {}건", sent);
    }
}
