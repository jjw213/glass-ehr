package com.glassehr.attendance;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.attendance.AnnualLeavePromotionMapper.DesignatedRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 간주 모드 사원의 연차 사용 시기 지정일 안내(#291). 근태 실적 기준이 간주(SCHEDULE)인 사원은 출근 타각이 없을 수 있어
 * 타각 때 띄우는 노무수령 거부 통지({@link LeavePromoRefusalService#onPunchIn})를 받지 못한다. 그래서 지정일 전날 18:00과
 * 당일 07:30(설정 {@code glassehr.leave-promo-reminder.eve-cron}·{@code day-cron})에 사내 메시지로 미리 알린다.
 * 보내는 사람은 근태 담당(인사 역할 HR) 중 한 명, 없으면 부서장이다(메시지는 대화방 참여자만 보낼 수 있다, V040).
 * 같은 본문을 이미 보냈으면 다시 보내지 않는다(재실행 안전). {@code glassehr.leave-promo-reminder.enabled=false}면 끈다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.leave-promo-reminder.enabled", havingValue = "true", matchIfMissing = true)
public class LeavePromoReminderBatch {

    /** msg_message.msg_kind(V104). ref_id = 2차 통지 ID(annual_leave_promo_notice). */
    public static final String MSG_KIND = "LEAVE_PROMO_REMIND";
    private static final Logger log = LoggerFactory.getLogger(LeavePromoReminderBatch.class);

    private final EnterCompanyRepository enters;
    private final AnnualLeavePromotionMapper promotions;
    private final AttendanceRecordPolicyService policies;
    private final MessageRepository messages;
    private final LeavePromoRefusalRepository refusals;
    private final ApproverResolver.Directory directory;
    private final Clock clock;
    private final TransactionTemplate transactions;

    @Autowired
    public LeavePromoReminderBatch(EnterCompanyRepository enters, AnnualLeavePromotionMapper promotions,
            AttendanceRecordPolicyService policies, MessageRepository messages, LeavePromoRefusalRepository refusals,
            ApproverResolver.Directory directory, PlatformTransactionManager manager) {
        this(enters, promotions, policies, messages, refusals, directory, manager, Clock.system(PunchDtos.SEOUL));
    }

    LeavePromoReminderBatch(EnterCompanyRepository enters, AnnualLeavePromotionMapper promotions,
            AttendanceRecordPolicyService policies, MessageRepository messages, LeavePromoRefusalRepository refusals,
            ApproverResolver.Directory directory, PlatformTransactionManager manager, Clock clock) {
        this.enters = enters;
        this.promotions = promotions;
        this.policies = policies;
        this.messages = messages;
        this.refusals = refusals;
        this.directory = directory;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
    }

    private ModuleWindow window;

    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    @Scheduled(cron = "${glassehr.leave-promo-reminder.eve-cron:0 0 18 * * *}", zone = "Asia/Seoul")
    public void eve() {
        LocalDateTime now = now();
        runAll(now.toLocalDate().plusDays(1), true, now);
    }

    @Scheduled(cron = "${glassehr.leave-promo-reminder.day-cron:0 30 7 * * *}", zone = "Asia/Seoul")
    public void day() {
        LocalDateTime now = now();
        runAll(now.toLocalDate(), false, now);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private void runAll(LocalDate target, boolean eve, LocalDateTime now) {
        int sent = 0;
        for (EnterCompany e : enters.findByActiveTrueOrderByEnterCdAsc()) {
            // 근태를 쓰지 않는(해지 뒤 읽기 전용 포함, #430) 고객사는 지정일 안내를 새로 보내지 않는다.
            if (window != null && !window.enabled(e.getEnterCd(), TenantModules.ATTENDANCE)) {
                continue;
            }
            try {
                sent += remind(e.getEnterCd(), target, eve, now);
            } catch (RuntimeException ex) {
                // 한 법인 실패로 나머지를 멈추지 않는다. 개인정보 없이 법인·사유만 남긴다.
                log.warn("지정일 안내 실패 enterCd={}: {} {}", e.getEnterCd(), ex.getClass().getSimpleName(),
                        ex.getMessage());
            }
        }
        log.info("연차 지정일 안내({} {}): {}건", target, eve ? "전날" : "당일", sent);
    }

    /**
     * 한 법인: target 이 지정일이고 그날 근태 실적 기준이 간주(SCHEDULE)인 사원에게 안내 메시지.
     *
     * @return 새로 보낸 건수
     */
    public int remind(String enterCd, LocalDate target, boolean eve, LocalDateTime now) {
        // 예약 실행의 내부 호출에서도 법인별로 대화방 생성부터 메시지 저장까지 함께 커밋한다.
        return transactions.execute(status -> sendReminders(enterCd, target, eve, now));
    }

    private int sendReminders(String enterCd, LocalDate target, boolean eve, LocalDateTime now) {
        int sent = 0;
        for (DesignatedRow d : promotions.findDesignated(enterCd, null, target)) {
            AttendanceRecordPolicyService.VersionView v = policies.resolve(enterCd, d.empId(), target).version();
            if (v == null || v.recordMode() != AttendanceRecordPolicyService.RecordMode.SCHEDULE) {
                continue; // 타각 모드는 출근 타각 때 통지한다
            }
            Optional<Long> sender = sender(enterCd, d.empId(), target);
            if (sender.isEmpty()) {
                log.info("지정일 안내 보낼 사람 없음 enterCd={} empId={}", enterCd, d.empId());
                continue;
            }
            String body = text(target, eve);
            long thread = messages.findOrCreateDirectThread(enterCd, d.empId(), sender.get());
            if (refusals.reminderSent(enterCd, thread, MSG_KIND, d.noticeId(), body)) {
                continue;
            }
            messages.insertSystemMessage(enterCd, thread, sender.get(), body, now, MSG_KIND, d.noticeId());
            sent++;
        }
        return sent;
    }

    /** 안내 문구. 근로기준법 제61조 제1항 제2호: 회사가 서면으로 지정한 사용 시기. */
    static String text(LocalDate target, boolean eve) {
        return "[연차 사용 시기 지정일 안내] " + (eve ? "내일(" : "오늘(") + target + ")은 회사가 연차 사용 촉진으로 "
                + "지정한 연차 유급휴가 사용일이에요(근로기준법 제61조). 회사는 이날 근로를 제공받지 않으니 출근하지 말고 "
                + "휴가를 사용해 주세요. 업무 지시를 받으면 근태 담당자에게 알려 주세요.";
    }

    private Optional<Long> sender(String enterCd, long empId, LocalDate date) {
        Optional<Long> hr = directory.activeWithRole(enterCd, AuthUser.ROLE_HR).stream()
                .filter(id -> id != empId).sorted().findFirst();
        if (hr.isPresent()) {
            return hr;
        }
        return directory.deptOf(enterCd, empId, date)
                .flatMap(dept -> directory.dept(enterCd, dept, date))
                .map(ApproverResolver.DeptInfo::headEmpId)
                .filter(id -> id != null && id != empId);
    }
}
