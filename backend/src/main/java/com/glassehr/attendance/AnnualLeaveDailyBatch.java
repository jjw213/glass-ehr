package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveLedgerMapper.SyncResultRow;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 연차 발생·소멸 매일 반영(#33). 매일 서울 시각 00:30(설정 {@code glassehr.annual-leave.batch-cron})에 법인별 모든 사원의
 * 연차 원장을 오늘 기준으로 맞춘다({@link AnnualLeaveLedgerService#sync}). 사원마다 따로 트랜잭션.
 * 사원별 결과(보류·불일치·실패)는 반영 결과 테이블(V112, #346)에 남겨 담당자가 API 로 본다.
 * {@code glassehr.annual-leave.batch-enabled=false}면 켜지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.annual-leave.batch-enabled", havingValue = "true", matchIfMissing = true)
public class AnnualLeaveDailyBatch {

    private static final Logger log = LoggerFactory.getLogger(AnnualLeaveDailyBatch.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final AnnualLeaveSyncResultService service;
    private final EmployeeRepository employees;

    public AnnualLeaveDailyBatch(AnnualLeaveSyncResultService service, EmployeeRepository employees) {
        this.service = service;
        this.employees = employees;
    }

    private ModuleWindow window;

    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    @Scheduled(cron = "${glassehr.annual-leave.batch-cron:0 30 0 * * *}", zone = "Asia/Seoul")
    public void run() {
        run(LocalDate.now(SEOUL));
    }

    void run(LocalDate today) {
        int done = 0;
        int unresolved = 0;
        int failed = 0;
        int conflicted = 0;
        Map<String, Boolean> attendanceOn = new HashMap<>();
        for (EmployeeRepository.EmpKey key : employees.findAllByOrderByEnterCdAscEmpIdAsc()) {
            // 근태를 쓰지 않는(해지 뒤 읽기 전용 포함, #430) 고객사는 연차를 새로 만들지 않는다.
            if (window != null && !attendanceOn.computeIfAbsent(key.getEnterCd(),
                    e -> window.enabled(e, TenantModules.ATTENDANCE))) {
                continue;
            }
            Long empId = key.getEmpId();
            // 한 사원 실패로 나머지를 멈추지 않는다. 실패는 결과 테이블에 사원 ID와 사유만 남긴다(개인정보 없음)
            SyncResultRow r = service.syncAndRecord(key.getEnterCd(), empId, today, AnnualLeaveLedgerService.BATCH_ACTOR);
            switch (r.status()) {
                case "DONE" -> done++;
                case "UNRESOLVED" -> unresolved++;
                case AnnualLeaveSyncResultService.FAILED -> {
                    failed++;
                    log.warn("연차 반영 실패 empId={}: {}", empId, r.failureReason());
                }
                default -> {
                    // SKIPPED(입사 전)
                }
            }
            if (r.conflictCount() > 0) {
                conflicted++;
            }
        }
        log.info("연차 반영 완료({}): 반영 {}명, 보류 {}명, 불일치 {}명, 실패 {}명", today, done, unresolved, conflicted,
                failed);
    }
}
