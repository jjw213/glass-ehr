package com.glassehr.attendance;

import com.glassehr.employee.EmployeeRepository;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 회사 휴가 발생·소멸 매일 반영(#160). 매일 서울 시각 00:40(설정 {@code glassehr.leave-grant.batch-cron})에 모든 사원의
 * 회사 휴가 원장을 오늘 기준으로 맞춘다({@link LeaveGrantService#sync}). 사원마다 따로 트랜잭션.
 * {@code glassehr.leave-grant.batch-enabled=false}면 켜지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.leave-grant.batch-enabled", havingValue = "true", matchIfMissing = true)
public class LeaveGrantDailyBatch {

    private static final Logger log = LoggerFactory.getLogger(LeaveGrantDailyBatch.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final LeaveGrantService service;
    private final EmployeeRepository employees;

    public LeaveGrantDailyBatch(LeaveGrantService service, EmployeeRepository employees) {
        this.service = service;
        this.employees = employees;
    }

    private ModuleWindow window;

    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    @Scheduled(cron = "${glassehr.leave-grant.batch-cron:0 40 0 * * *}", zone = "Asia/Seoul")
    public void run() {
        LocalDate today = LocalDate.now(SEOUL);
        // 대상자 조건 평가 결과(법인·규칙·발생일별)를 이번 실행 동안 사원 사이에 같이 쓴다.
        Map<String, List<Long>> targetCache = new HashMap<>();
        int granted = 0;
        int expired = 0;
        int failed = 0;
        Map<String, Boolean> attendanceOn = new HashMap<>();
        for (EmployeeRepository.EmpKey key : employees.findAllByOrderByEnterCdAscEmpIdAsc()) {
            // 근태를 쓰지 않는(해지 뒤 읽기 전용 포함, #430) 고객사는 휴가를 새로 만들지 않는다.
            if (window != null && !attendanceOn.computeIfAbsent(key.getEnterCd(),
                    e -> window.enabled(e, TenantModules.ATTENDANCE))) {
                continue;
            }
            try {
                LeaveGrantService.SyncResult r = service.sync(key.getEnterCd(), key.getEmpId(), today, targetCache);
                granted += r.granted() + r.carried();
                expired += r.expired();
            } catch (RuntimeException ex) {
                // 한 사원 실패로 나머지를 멈추지 않는다. 사원 ID와 사유만 남긴다(개인정보 없음)
                failed++;
                log.warn("회사 휴가 반영 실패 empId={}: {} {}", key.getEmpId(), ex.getClass().getSimpleName(),
                        ex.getMessage());
            }
        }
        log.info("회사 휴가 반영 완료({}): 발생 {}건, 소멸 {}건, 실패 {}명", today, granted, expired, failed);
    }
}
