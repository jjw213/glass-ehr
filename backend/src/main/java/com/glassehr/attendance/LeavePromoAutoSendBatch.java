package com.glassehr.attendance;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.attendance.AnnualLeavePromotionDtos.Stage;
import com.glassehr.attendance.AnnualLeavePromotionMapper.NoticeRow;
import com.glassehr.attendance.AnnualLeavePromotionRules.Schedule;
import com.glassehr.attendance.AnnualLeavePromotionService.Batch;
import com.glassehr.attendance.LeavePromoSettingService.Coverage;
import com.glassehr.attendance.LeavePromoSettingService.SecondDateRule;
import com.glassehr.attendance.LeavePromoSettingService.SendMode;
import com.glassehr.attendance.LeavePromoSettingService.Setting;
import com.glassehr.attendance.LeavePromoSettingRepository.PendingAlert;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.AuthUserResolver;
import com.glassehr.auth.Permission;
import com.glassehr.message.MessageService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연차 사용 촉진 자동 발송·담당자 알림 배치(#303). 매일 서울 시각 05:00({@code glassehr.leave-promo-auto.cron}).
 * 기한 계산은 {@link AnnualLeavePromotionRules}(legal_rate) 그대로 쓰고, 회사 설정({@link LeavePromoSettingService})만 본다.
 * <ul>
 *   <li>설정이 사용 안 함이면 아무것도 하지 않는다. 적용 대상(1년 미만 적용·대상자 조건) 밖 묶음도 건너뛴다.</li>
 *   <li>AUTO: 1차 촉구 통지 가능 기간에 들어선 첫 실행(보통 기간 첫날)에 전자 통지로 보낸다
 *       (근로기준법 제61조 제1항 제1호·제2항 제1호). 기간 밖이면 보내지 않는다. 같은 묶음은 한 번만(통지 유일키·자동 기록).</li>
 *   <li>2차 지정 통보는 날짜를 회사가 정해야 하므로(제61조 제1항 제2호) 자동 확정하지 않는다. AUTO 면 통보가 가능해진 첫 실행에,
 *       MANUAL 이면 기한 remind_days 일 전부터 담당자에게 알린다(EVEN_DRAFT 면 균등 배분 초안 안내).</li>
 *   <li>MANUAL 의 1차 촉구도 기한 remind_days 일 전부터 담당자에게 알린다. 발송 실패·기준값 없음도 알린다.</li>
 * </ul>
 * 알림은 사내 메시지(LEAVE_PROMO_ALERT)로 근태 담당(인사 역할 HR)에게 본문 길이에 맞게 묶어 보낸다.
 * 묶음·종류마다 leave_promo_auto_log 에 한 번만 남겨 재실행해도 중복 알림이 없다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "glassehr.leave-promo-auto.enabled", havingValue = "true", matchIfMissing = true)
public class LeavePromoAutoSendBatch {

    public static final String MSG_KIND = "LEAVE_PROMO_ALERT";
    static final String ACTOR = "SYSTEM_AUTO";
    static final String FIRST_SENT = "FIRST_SENT";
    static final String FIRST_FAILED = "FIRST_FAILED";
    static final String FIRST_REMIND = "FIRST_REMIND";
    static final String SECOND_REMIND = "SECOND_REMIND";
    static final String NO_RATE = "NO_RATE";
    /** 기준값 없음 기록의 묶음 자리(트랙 모름). 사용기간 자리는 실행 월 1일이라 같은 달에는 한 번만 알린다. */
    static final String ANY_TRACK = "ANY";
    private static final Logger log = LoggerFactory.getLogger(LeavePromoAutoSendBatch.class);

    /** 한 번 실행 결과(법인 하나). */
    public record Result(int sent, int alerts) {
    }

    private final EnterCompanyRepository enters;
    private final EmployeeRepository employees;
    private final AnnualLeavePromotionMapper notices;
    private final AnnualLeavePromotionService promotions;
    private final LeavePromoSettingService settings;
    private final LeavePromoSettingRepository repo;
    private final MessageRepository messages;
    private final ApproverResolver.Directory directory;
    private final TransactionTemplate transactions;
    private final AuthUserResolver auth;
    private final Clock clock;

    @Autowired
    public LeavePromoAutoSendBatch(EnterCompanyRepository enters, EmployeeRepository employees,
            AnnualLeavePromotionMapper notices, AnnualLeavePromotionService promotions,
            LeavePromoSettingService settings, LeavePromoSettingRepository repo, MessageRepository messages,
            ApproverResolver.Directory directory, AuthUserResolver auth, PlatformTransactionManager manager) {
        this(enters, employees, notices, promotions, settings, repo, messages, directory, auth, manager,
                Clock.system(PunchDtos.SEOUL));
    }

    LeavePromoAutoSendBatch(EnterCompanyRepository enters, EmployeeRepository employees,
            AnnualLeavePromotionMapper notices, AnnualLeavePromotionService promotions,
            LeavePromoSettingService settings, LeavePromoSettingRepository repo, MessageRepository messages,
            ApproverResolver.Directory directory, AuthUserResolver auth, PlatformTransactionManager manager, Clock clock) {
        this.enters = enters;
        this.employees = employees;
        this.notices = notices;
        this.promotions = promotions;
        this.settings = settings;
        this.repo = repo;
        this.messages = messages;
        this.directory = directory;
        this.auth = auth;
        this.transactions = new TransactionTemplate(manager);
        this.clock = clock;
    }

    private ModuleWindow window;

    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    @Scheduled(cron = "${glassehr.leave-promo-auto.cron:0 0 5 * * *}", zone = "Asia/Seoul")
    public void daily() {
        int sent = 0;
        for (EnterCompany e : enters.findByActiveTrueOrderByEnterCdAsc()) {
            // 근태를 쓰지 않는(해지 뒤 읽기 전용 포함, #430) 고객사는 사용 촉진을 새로 보내지 않는다.
            if (window != null && !window.enabled(e.getEnterCd(), TenantModules.ATTENDANCE)) {
                continue;
            }
            try {
                sent += run(e.getEnterCd()).sent();
            } catch (RuntimeException ex) {
                // 한 법인 실패로 나머지를 멈추지 않는다. 개인정보 없이 법인·사유만 남긴다.
                log.warn("연차 촉진 자동 발송 실패 enterCd={}: {} {}", e.getEnterCd(), ex.getClass().getSimpleName(),
                        ex.getMessage());
            }
        }
        log.info("연차 촉진 자동 발송: {}건", sent);
    }

    /** 한 법인 실행. 오늘은 서울 날짜. */
    public Result run(String enterCd) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
        LocalDate today = now.toLocalDate();
        Setting setting = settings.current(enterCd, today);
        if (!setting.enabled()) {
            return new Result(0, 0);
        }
        Coverage coverage = settings.coverage(enterCd, setting, today);
        Map<Long, List<NoticeRow>> byEmp = new HashMap<>();
        for (NoticeRow r : notices.findFrom(enterCd, today)) {
            byEmp.computeIfAbsent(r.empId(), k -> new ArrayList<>()).add(r);
        }
        int sent = 0;
        List<Long> alerts = new ArrayList<>();
        for (Employee e : employees.findByEnterCdAndRetireDateIsNullOrderByEmpNoAsc(enterCd)) {
            List<Batch> batches;
            try {
                batches = promotions.batches(enterCd, e.getEmpId(), today);
            } catch (LegalRateException ex) {
                logOnce(enterCd, e, ANY_TRACK, today.withDayOfMonth(1), NO_RATE, today, null,
                        "기준값 없음: " + ex.getMessage(), now, alerts);
                continue;
            }
            List<NoticeRow> rows = byEmp.getOrDefault(e.getEmpId(), List.of());
            for (Batch b : batches) {
                if (b.unused().signum() <= 0) {
                    continue;
                }
                NoticeRow first = find(rows, b, Stage.FIRST);
                Schedule s = b.schedule();
                if (first == null) {
                    if (!coverage.covers(e.getEmpId(), b.track())) {
                        continue;
                    }
                    if (setting.sendMode() == SendMode.AUTO) {
                        sent += autoFirst(enterCd, e, b, today, now, alerts);
                    } else if (within(today, s.firstNoticeTo(), setting.remindDays())) {
                        logOnce(enterCd, e, b.track().name(), b.useEndDate(), FIRST_REMIND, today, null,
                                "1차 촉구 기한 " + s.firstNoticeTo(), now, alerts);
                    }
                    continue;
                }
                boolean secondPossible = find(rows, b, Stage.SECOND) == null && first.planSubmittedAt() == null
                        && first.replyDeadline() != null && today.isAfter(first.replyDeadline())
                        && !today.isAfter(s.secondNoticeDeadline());
                if (secondPossible && (setting.sendMode() == SendMode.AUTO
                        || within(today, s.secondNoticeDeadline(), setting.remindDays()))) {
                    String how = setting.secondDateRule() == SecondDateRule.EVEN_DRAFT
                            ? "균등 배분 초안을 확인해 발송해 주세요" : "사용 시기를 지정해 발송해 주세요";
                    logOnce(enterCd, e, b.track().name(), b.useEndDate(), SECOND_REMIND, today, first.noticeId(),
                            "2차 지정 통보 기한 " + s.secondNoticeDeadline() + ", " + how, now, alerts);
                }
            }
        }
        notify(enterCd, now);
        return new Result(sent, alerts.size());
    }

    private int autoFirst(String enterCd, Employee e, Batch b, LocalDate today, LocalDateTime now, List<Long> alerts) {
        Schedule s = b.schedule();
        // 근로기준법 제61조 제1항 제1호·제2항 제1호: 통지 가능 기간 밖이면 보내지 않는다(기간 전에는 기다리고, 지나면 미통지자 목록).
        if (today.isBefore(s.firstNoticeFrom()) || today.isAfter(s.firstNoticeTo())) {
            return 0;
        }
        String track = b.track().name();
        if (repo.autoLogged(enterCd, e.getEmpId(), track, b.useEndDate(), FIRST_SENT)) {
            return 0;
        }
        try {
            Boolean ok = transactions.execute(st -> {
                long noticeId = promotions.sendFirstAuto(enterCd, e.getEmpId(), b.track(), b.useEndDate(), ACTOR);
                repo.insertAutoLog(enterCd, e.getEmpId(), track, b.useEndDate(), FIRST_SENT, today, noticeId,
                        "1차 촉구 전자 통지 자동 발송", now);
                return true;
            });
            return Boolean.TRUE.equals(ok) ? 1 : 0;
        } catch (DuplicateKeyException ex) {
            return 0; // 같은 묶음을 이미 보냈다(담당자 수동 발송과 겹침)
        } catch (RuntimeException ex) {
            logOnce(enterCd, e, track, b.useEndDate(), FIRST_FAILED, today, null,
                    "1차 촉구 자동 발송 실패: " + ex.getMessage(), now, alerts);
            return 0;
        }
    }

    /** 기한(deadline) remindDays 일 전부터 기한 당일까지. remindDays 0 이면 알리지 않는다. */
    static boolean within(LocalDate today, LocalDate deadline, int remindDays) {
        return remindDays > 0 && !today.isAfter(deadline) && !today.isBefore(deadline.minusDays(remindDays));
    }

    private static NoticeRow find(List<NoticeRow> rows, Batch b, Stage stage) {
        for (NoticeRow r : rows) {
            if (r.track().equals(b.track().name()) && r.useEndDate().equals(b.useEndDate())
                    && r.stage().equals(stage.name())) {
                return r;
            }
        }
        return null;
    }

    private void logOnce(String enterCd, Employee e, String track, LocalDate useEnd, String action, LocalDate today,
            Long noticeId, String detail, LocalDateTime now, List<Long> alerts) {
        if (repo.autoLogged(enterCd, e.getEmpId(), track, useEnd, action)) {
            return;
        }
        String d = detail.length() > 450 ? detail.substring(0, 450) : detail;
        try {
            long id = transactions.execute(st -> repo.insertAutoLog(enterCd, e.getEmpId(), track, useEnd, action,
                    today, noticeId, d, now));
            alerts.add(id);
        } catch (DuplicateKeyException ex) {
            // 동시에 실행된 다른 배치가 먼저 남겼다
        }
    }

    private boolean canReadAll(String enterCd, long empId) {
        return repo.activeLogin(enterCd, empId)
                .flatMap(login -> auth.resolve(enterCd, login, enterCd, null))
                .filter(user -> user.has(Permission.EMP_READ_ALL)).isPresent();
    }

    /** 기한이 지난 미전달 건도 재시도한다. 모든 메시지와 전달 완료 시각을 함께 커밋한다. */
    private void notify(String enterCd, LocalDateTime now) {
        try {
            transactions.executeWithoutResult(st -> {
                List<PendingAlert> pending = repo.lockPendingAlerts(enterCd);
                if (pending.isEmpty()) {
                    return;
                }
                List<Long> hrs = directory.activeWithRole(enterCd, AuthUser.ROLE_HR).stream()
                        .filter(id -> canReadAll(enterCd, id)).sorted().toList();
                if (hrs.isEmpty()) {
                    return;
                }
                for (long to : hrs) {
                    Optional<Long> from = hrs.stream().filter(id -> id != to).findFirst()
                            .or(() -> directory.deptOf(enterCd, to, now.toLocalDate())
                                    .flatMap(dept -> directory.dept(enterCd, dept, now.toLocalDate()))
                                    .map(ApproverResolver.DeptInfo::headEmpId)
                                    .filter(id -> id != to && canReadAll(enterCd, id)));
                    if (from.isEmpty()) {
                        return; // 권한 있는 HR이 한 명뿐이고 부서장도 참여할 수 없다.
                    }
                    long thread = messages.findOrCreateDirectThread(enterCd, to, from.get());
                    sendAlerts(enterCd, thread, from.get(), pending, now);
                }
                repo.markDelivered(enterCd, pending, now);
            });
        } catch (RuntimeException ex) {
            log.warn("연차 촉진 알림 실패 enterCd={}: {}", enterCd, ex.getClass().getSimpleName());
        }
    }

    private void sendAlerts(String enterCd, long thread, long from, List<PendingAlert> pending, LocalDateTime now) {
        String header = "[연차 사용 촉진 알림] 처리할 일 총 " + pending.size() + "건";
        StringBuilder body = new StringBuilder(header);
        long ref = pending.getFirst().logId();
        for (PendingAlert alert : pending) {
            String line = "\n- " + alert.line();
            // 사번(12자)·이름(100자)·상세(500자)는 한 줄씩 온전히 들어간다.
            if (body.length() + line.length() > MessageService.MAX_TEXT_LENGTH) {
                messages.insertSystemMessage(enterCd, thread, from, body.toString(), now, MSG_KIND, ref);
                body.setLength(header.length());
                ref = alert.logId();
            }
            body.append(line);
        }
        messages.insertSystemMessage(enterCd, thread, from, body.toString(), now, MSG_KIND, ref);
    }
}
