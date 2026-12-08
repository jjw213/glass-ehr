package com.glassehr.attendance;

import com.glassehr.employee.EmployeeRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 연차 발생·소멸 매일 반영(#33). 매일 서울 시각 00:30(설정 {@code glassehr.annual-leave.batch-cron})에 법인별 모든 사원의
 * 연차 원장을 오늘 기준으로 맞춘다({@link AnnualLeaveLedgerService#sync}). 사원마다 따로 트랜잭션.
 * {@code glassehr.annual-leave.batch-enabled=false}면 켜지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.annual-leave.batch-enabled", havingValue = "true", matchIfMissing = true)
public class AnnualLeaveDailyBatch {

    private static final Logger log = LoggerFactory.getLogger(AnnualLeaveDailyBatch.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final AnnualLeaveLedgerService service;
    private final EmployeeRepository employees;
    public AnnualLeaveDailyBatch(AnnualLeaveLedgerService service, EmployeeRepository employees) {
        this.service = service;
        this.employees = employees;
    }

    @Scheduled(cron = "${glassehr.annual-leave.batch-cron:0 30 0 * * *}", zone = "Asia/Seoul")
    public void run() {
        LocalDate today = LocalDate.now(SEOUL);
        int done = 0;
        int unresolved = 0;
        int failed = 0;
        for (EmployeeRepository.EmpKey key : employees.findAllByOrderByEnterCdAscEmpIdAsc()) {
            Long empId = key.getEmpId();
            try {
                AnnualLeaveLedgerService.Outcome o = service.sync(key.getEnterCd(), empId, today);
                if ("UNRESOLVED".equals(o.status())) {
                    unresolved++;
                    log.info("연차 반영 보류 empId={}: {}", empId, o.unresolved().get(0));
                } else if ("DONE".equals(o.status())) {
                    done++;
                }
                if (!o.conflicts().isEmpty()) {
                    log.warn("연차 원장과 재계산이 달라요 empId={}: {}", empId, o.conflicts());
                }
            } catch (RuntimeException ex) {
                // 한 사원 실패로 나머지를 멈추지 않는다. 사원 ID와 사유만 남긴다(개인정보 없음)
                failed++;
                log.warn("연차 반영 실패 empId={}: {} {}", empId, ex.getClass().getSimpleName(), ex.getMessage());
            }
        }
        log.info("연차 반영 완료({}): 반영 {}명, 보류 {}명, 실패 {}명", today, done, unresolved, failed);
    }
}
