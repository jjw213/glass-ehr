package com.glassehr.appointment;

import com.glassehr.auth.AccountAutoService;
import com.glassehr.employee.EmployeeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 미래 날짜 발령 반영(#59). 매일 서울 시각 00:05(설정 {@code glassehr.appointment.sync-cron})에 모든 사원의 현재
 * 소속·직급·직책·재직상태를 오늘 기준 발령 이력으로 맞춘다. 사원마다 따로 트랜잭션을 연다.
 * 반영한 뒤 그 사원 로그인 계정을 재직 상태에 맞춘다(#445: 입사일 도래 사용, 퇴직일 다음 날 사용 중지·세션 종료,
 * 복직·재입사 다시 사용).
 * {@code glassehr.appointment.sync-enabled=false}면 켜지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.appointment.sync-enabled", havingValue = "true", matchIfMissing = true)
public class AppointmentDailySync {

    private static final Logger log = LoggerFactory.getLogger(AppointmentDailySync.class);

    private final AppointmentService service;
    private final EmployeeRepository employees;
    private final AccountAutoService accounts;

    public AppointmentDailySync(AppointmentService service, EmployeeRepository employees, AccountAutoService accounts) {
        this.service = service;
        this.employees = employees;
        this.accounts = accounts;
    }

    @Scheduled(cron = "${glassehr.appointment.sync-cron:0 5 0 * * *}", zone = "Asia/Seoul")
    public void run() {
        int changed = 0;
        int accountChanged = 0;
        int failed = 0;
        // 법인별로 그 법인 발령 이력만 보고 반영한다(#124, docs/tenant-design.md 8장)
        for (EmployeeRepository.EmpKey key : employees.findAllByOrderByEnterCdAscEmpIdAsc()) {
            Long empId = key.getEmpId();
            try {
                if (service.syncEmployee(key.getEnterCd(), empId)) {
                    changed++;
                }
                if (accounts.reconcile(key.getEnterCd(), empId)) {
                    accountChanged++;
                }
            } catch (RuntimeException ex) {
                // 한 사원 실패로 나머지를 멈추지 않는다. 사원 ID만 남긴다(개인정보 없음)
                failed++;
                log.warn("발령 반영 실패 empId={}: {}", empId, ex.getClass().getSimpleName());
            }
        }
        log.info("발령 반영 완료: 바뀐 사원 {}명, 바뀐 계정 {}개, 실패 {}명", changed, accountChanged, failed);
    }
}
