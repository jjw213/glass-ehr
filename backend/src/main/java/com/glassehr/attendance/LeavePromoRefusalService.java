package com.glassehr.attendance;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.attendance.AnnualLeavePromotionMapper.DesignatedRow;
import com.glassehr.attendance.LeavePromoRefusalRepository.Row;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.message.MessageRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 사용 촉진 지정일 출근 시 노무수령 거부 통지(#291).
 * <p>
 * 근로기준법 제61조 제1항 제2호: 사용자가 미사용 휴가의 사용 시기를 정해 서면으로 통보(2차 지정, #35)했는데도 근로자가
 * 쓰지 않으면 사용자는 미사용 휴가를 보상할 의무가 없다. 고용노동부 행정해석(근로기준과-351 등)은 지정일에 근로자가 출근하면
 * 사용자가 노무수령 거부 의사를 명확히 표시해야 하고, 그렇지 않고 근로를 받으면 보상 의무가 남을 수 있다고 본다.
 * 이 서비스는 그 표시를 지정일 출근 타각(웹·휴대폰) 때 자동으로, 또는 근태 담당이 수동으로 남기고 사원 확인을 받는다.
 * 통지 기록은 증빙이라 추가만 한다({@link LeavePromoRefusalRepository}).
 */
@Service
public class LeavePromoRefusalService {

    public static final String CHANNEL_PUNCH = "PUNCH";
    public static final String CHANNEL_MANUAL = "MANUAL";
    /** msg_message.msg_kind(V104): 지정일 출근 관리자 알림. ref_id = refusal_id. */
    public static final String MSG_KIND = "LEAVE_PROMO_REFUSAL";

    private final AnnualLeavePromotionMapper promotions;
    private final LeavePromoRefusalRepository refusals;
    private final EmployeeRepository employees;
    private final AttendancePunchRepository punches;
    private final MessageRepository messages;
    private final ApproverResolver.Directory directory;
    private final LeavePromoSettingService settings;
    private final Clock clock;

    @Autowired
    public LeavePromoRefusalService(AnnualLeavePromotionMapper promotions, LeavePromoRefusalRepository refusals,
            EmployeeRepository employees, AttendancePunchRepository punches, MessageRepository messages,
            ApproverResolver.Directory directory, LeavePromoSettingService settings) {
        this(promotions, refusals, employees, punches, messages, directory, settings, Clock.system(PunchDtos.SEOUL));
    }

    LeavePromoRefusalService(AnnualLeavePromotionMapper promotions, LeavePromoRefusalRepository refusals,
            EmployeeRepository employees, AttendancePunchRepository punches, MessageRepository messages,
            ApproverResolver.Directory directory, LeavePromoSettingService settings, Clock clock) {
        this.settings = settings;
        this.promotions = promotions;
        this.refusals = refusals;
        this.employees = employees;
        this.punches = punches;
        this.messages = messages;
        this.directory = directory;
        this.clock = clock;
    }

    /** 사원 화면에 띄우는 통지 문구. 통지 당시 값을 기록에 남긴다(notice_text). */
    static String noticeText(LocalDate date) {
        return "오늘(" + date + ")은 연차 사용시기로 지정된 날이라 근로를 제공받지 않습니다. 업무를 중단하고 퇴근해 주세요. "
                + "(근로기준법 제61조에 따라 회사가 서면으로 지정한 연차 유급휴가 사용일)";
    }

    /** 통지 한 건. channel PUNCH(출근 타각) / MANUAL(관리자 수동). */
    public record NoticeView(long refusalId, long empId, LocalDate designatedDate, String channel,
            OffsetDateTime notifiedAt, String notifiedBy, String noticeText, OffsetDateTime acknowledgedAt) {

        static NoticeView of(Row r) {
            return new NoticeView(r.refusalId(), r.empId(), r.designatedDate(), r.channel(),
                    PunchDtos.seoul(r.notifiedAt()), r.notifiedBy(), r.noticeText(),
                    PunchDtos.seoul(r.acknowledgedAt()));
        }
    }

    /** 근태 담당 화면 한 줄: 지정일인 사원, 그날 첫 출근 타각, 통지·확인 상태. */
    public record DayRow(long empId, String empNo, String name, OffsetDateTime firstInAt, NoticeView notice) {
    }

    public record ManualRequest(@jakarta.validation.constraints.NotNull Long empId) {
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    /** 이 사원에게 date 가 2차 지정 통보로 지정된 휴가일인가. */
    @Transactional(readOnly = true)
    public boolean isDesignated(String enterCd, long empId, LocalDate date) {
        return designated(enterCd, empId, date).isPresent();
    }

    /**
     * 연장·휴일근로 신청·결재 경고(#291). date 가 이 사원의 지정일이면 경고 문구, 아니면 {@code null}.
     * 막지는 않는다: 결재자는 사유를 적어야 승인할 수 있다({@code ApprovalCompletionHandler#approvalWarning}).
     */
    @Transactional(readOnly = true)
    public String warning(String enterCd, long empId, LocalDate date) {
        if (!isDesignated(enterCd, empId, date)) {
            return null;
        }
        return date + "은 연차 사용 시기 지정일(근로기준법 제61조, 연차 사용 촉진 2차 통보)이에요. "
                + "이날 근로를 받으면 미사용 연차 보상 의무가 남을 수 있어요.";
    }

    private Optional<DesignatedRow> designated(String enterCd, long empId, LocalDate date) {
        return promotions.findDesignated(enterCd, empId, date).stream().findFirst();
    }

    /**
     * 출근 타각 직후(같은 트랜잭션, {@link PunchService#record}). 지정일이면 통지를 남기고 관리자에게 알린다.
     * 같은 날 이미 통지했으면(타각 두 번, 수동 통지 뒤 타각) 새로 남기지 않는다.
     *
     * @return 새로 남긴 통지. 지정일이 아니거나 이미 통지했으면 빈 값
     */
    @Transactional
    public Optional<NoticeView> onPunchIn(String enterCd, long empId, String loginId, LocalDate date,
            LocalDateTime at, long punchId) {
        // 회사 설정(#303)으로 노무수령 거부 통지를 끄면 타각 때 남기지 않는다.
        if (!settings.current(enterCd, date).refusalNotice()) {
            return Optional.empty();
        }
        Optional<DesignatedRow> d = designated(enterCd, empId, date);
        if (d.isEmpty() || refusals.findOne(enterCd, empId, date).isPresent()) {
            return Optional.empty();
        }
        Row row = new Row(null, empId, date, d.get().noticeId(), CHANNEL_PUNCH, punchId, at, loginId,
                noticeText(date), null);
        Optional<Long> id = refusals.insert(enterCd, row);
        if (id.isEmpty()) {
            return Optional.empty();
        }
        notifyManagers(enterCd, empId, date, at, id.get());
        return refusals.findByEnterCdAndId(enterCd, id.get()).map(NoticeView::of);
    }

    /** 오늘 내 통지(확인 전·후 모두). 없으면 빈 값. */
    @Transactional(readOnly = true)
    public Optional<NoticeView> mineToday(AuthUser user) {
        if (user.empId() == null) {
            return Optional.empty();
        }
        return refusals.findOne(user.enterCd(), user.empId(), now().toLocalDate()).map(NoticeView::of);
    }

    /** 사원 본인 확인. 다른 사원·다른 법인 통지는 404, 이미 확인했으면 처음 확인 시각 그대로. */
    @Transactional
    public NoticeView acknowledge(AuthUser user, long refusalId) {
        Row r = refusals.findByEnterCdAndId(user.enterCd(), refusalId)
                .filter(x -> user.empId() != null && x.empId() == user.empId())
                .orElseThrow(() -> AttendanceException.notFound("통지를 찾을 수 없어요: " + refusalId));
        if (r.acknowledgedAt() == null) {
            refusals.acknowledge(user.enterCd(), refusalId, r.empId(), now());
        }
        return refusals.findByEnterCdAndId(user.enterCd(), refusalId).map(NoticeView::of).orElseThrow();
    }

    /** 근태 담당: 그날 지정일인 사원 전체와 출근·통지·확인 현황. */
    @Transactional(readOnly = true)
    public List<DayRow> day(AuthUser user, LocalDate date) {
        String enterCd = user.enterCd();
        List<DesignatedRow> list = promotions.findDesignated(enterCd, null, date);
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, Employee> emps = employees.findByEnterCdAndEmpIdIn(enterCd,
                list.stream().map(DesignatedRow::empId).toList()).stream()
                .collect(Collectors.toMap(Employee::getEmpId, Function.identity()));
        Map<Long, Row> notices = refusals.findByDate(enterCd, date).stream()
                .collect(Collectors.toMap(Row::empId, Function.identity()));
        return list.stream()
                .filter(d -> emps.containsKey(d.empId()))
                .map(d -> {
                    Employee e = emps.get(d.empId());
                    Row n = notices.get(d.empId());
                    return new DayRow(d.empId(), e.getEmpNo(), e.getName(), firstIn(enterCd, d.empId(), date),
                            n == null ? null : NoticeView.of(n));
                })
                .sorted(Comparator.comparing(DayRow::empNo, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /** 근태 담당 수동 통지(오늘만: 타각 없이 출근한 사원 등). 지정일이 아니면 400, 이미 통지했으면 409. */
    @Transactional
    public NoticeView manual(AuthUser user, long empId) {
        String enterCd = user.enterCd();
        LocalDateTime now = now();
        LocalDate today = now.toLocalDate();
        employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원을 찾을 수 없어요: " + empId));
        if (!settings.current(enterCd, today).refusalNotice()) {
            throw AttendanceException.conflict("지정일 출근 노무수령 거부 통지를 쓰지 않도록 설정돼 있어요");
        }
        DesignatedRow d = designated(enterCd, empId, today).orElseThrow(() -> new AttendanceException(
                HttpStatus.BAD_REQUEST, "오늘은 이 사원의 연차 사용 시기 지정일이 아니에요", List.of()));
        Row row = new Row(null, empId, today, d.noticeId(), CHANNEL_MANUAL, null, now, user.loginId(),
                noticeText(today), null);
        long id = refusals.insert(enterCd, row)
                .orElseThrow(() -> AttendanceException.conflict("오늘 이미 통지했어요"));
        return refusals.findByEnterCdAndId(enterCd, id).map(NoticeView::of).orElseThrow();
    }

    private OffsetDateTime firstIn(String enterCd, long empId, LocalDate date) {
        return punches.findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc(enterCd, empId, date).stream()
                .filter(p -> p.getType() == AttendancePunch.Type.IN)
                .findFirst()
                .map(p -> PunchDtos.seoul(p.getPunchedAt()))
                .orElse(null);
    }

    /**
     * 부서장(인사발령 소속 부서의 조직 이력 부서장)과 근태 담당(인사 역할 HR 보유자)에게 사원–관리자 1:1 대화방 시스템 메시지.
     * 메시지는 대화방 참여자만 보낼 수 있어(V040) 보낸 사람은 출근한 사원으로 두고 종류로 시스템 메시지임을 표시한다.
     */
    private void notifyManagers(String enterCd, long empId, LocalDate date, LocalDateTime at, long refusalId) {
        Set<Long> to = new LinkedHashSet<>();
        directory.deptOf(enterCd, empId, date)
                .flatMap(dept -> directory.dept(enterCd, dept, date))
                .map(ApproverResolver.DeptInfo::headEmpId)
                .ifPresent(to::add);
        to.addAll(directory.activeWithRole(enterCd, AuthUser.ROLE_HR));
        to.remove(empId);
        if (to.isEmpty()) {
            return;
        }
        String who = employees.findByEnterCdAndEmpId(enterCd, empId)
                .map(e -> e.getName() + "(" + e.getEmpNo() + ")").orElse("사원 " + empId);
        String body = "[연차 지정일 출근] " + who + "님이 연차 사용 시기 지정일(" + date + ")에 출근 타각했어요("
                + at.toLocalTime().truncatedTo(ChronoUnit.MINUTES) + "). 노무수령 거부 통지를 보냈어요. "
                + "업무 지시를 하지 말고 퇴근하도록 해 주세요. 현황: 근태 > 연차 사용 촉진 > 지정일 출근";
        for (long manager : to) {
            long thread = messages.findOrCreateDirectThread(enterCd, empId, manager);
            messages.insertSystemMessage(enterCd, thread, empId, body, at, MSG_KIND, refusalId);
        }
    }
}
