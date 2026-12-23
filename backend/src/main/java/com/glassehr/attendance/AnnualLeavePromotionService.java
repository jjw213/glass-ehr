package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeavePromotionDtos.DeliveryMethod;
import com.glassehr.attendance.AnnualLeavePromotionDtos.NoticeView;
import com.glassehr.attendance.AnnualLeavePromotionDtos.PlanRequest;
import com.glassehr.attendance.AnnualLeavePromotionDtos.ReceiptRequest;
import com.glassehr.attendance.AnnualLeavePromotionDtos.SendRequest;
import com.glassehr.attendance.AnnualLeavePromotionDtos.Stage;
import com.glassehr.attendance.AnnualLeavePromotionDtos.TargetView;
import com.glassehr.attendance.AnnualLeavePromotionMapper.NoticeRow;
import com.glassehr.attendance.AnnualLeavePromotionRules.Schedule;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.AnnualLeavePromotionRules.WorkerType;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentException;
import com.glassehr.document.DocumentService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 유급휴가 사용 촉진 통지(#35, 근로기준법 제61조). 기한 계산은 {@link AnnualLeavePromotionRules}, 기준값은
 * {@link AnnualLeavePromotionLegalRates}(legal_rate).
 *
 * <ul>
 *   <li>대상: 원장(#33) 발생분 중 사용기간이 오늘 이후까지이고 미사용 일수가 남은 것. 같은 사용기간 마지막 날·트랙끼리 묶는다.
 *       1년 미만 발생분(MONTHLY_FIRST_YEAR)은 제61조 제2항, 그 밖은 제1항.</li>
 *   <li>1차 촉구(제61조 제1항 제1호·제2항 제1호): 통지 가능 기간 안에서만 보낸다. 미사용 일수를 알리고 사용 시기 통보를 요구한다.</li>
 *   <li>사원 회신(제1호): 촉구를 받은 날부터 10일(기준값) 이내 사용 시기 제출. 받은 날은 수신 확인으로 남긴다.</li>
 *   <li>2차 지정 통보(제61조 제1항 제2호·제2항 제2호): 회신 기한이 지나도록 제출이 없으면 기한까지 회사가 사용 시기를 지정해
 *       서면 통보한다. 전자 통지도 서면으로 남긴다(통지문·발송·수신 시각 보존).</li>
 * </ul>
 */
@Service
public class AnnualLeavePromotionService {

    static final String MONTHLY_FIRST_YEAR = "MONTHLY_FIRST_YEAR";
    static final String FIRST_NOT_SENT = "FIRST_NOT_SENT";
    static final String SECOND_NOT_SENT = "SECOND_NOT_SENT";

    private final AnnualLeavePromotionMapper notices;
    private final AnnualLeavePromotionLegalRates rates;
    private final AnnualLeaveUsage annual;
    private final EmployeeRepository employees;
    private final WorkHoursService workHours;
    private final LeaveRequestRepository leaveRequests;
    private final LeaveRequestDayRepository leaveRequestDays;
    private final LeavePromoSettingService settings;
    private final DocumentService documents;
    private final Clock clock;

    @Autowired
    public AnnualLeavePromotionService(AnnualLeavePromotionMapper notices, AnnualLeavePromotionLegalRates rates,
            AnnualLeaveUsage annual, EmployeeRepository employees, WorkHoursService workHours,
            LeaveRequestRepository leaveRequests, LeaveRequestDayRepository leaveRequestDays,
            LeavePromoSettingService settings, DocumentService documents) {
        this(notices, rates, annual, employees, workHours, leaveRequests, leaveRequestDays, settings, documents,
                Clock.system(PunchDtos.SEOUL));
    }

    AnnualLeavePromotionService(AnnualLeavePromotionMapper notices, AnnualLeavePromotionLegalRates rates,
            AnnualLeaveUsage annual, EmployeeRepository employees, WorkHoursService workHours,
            LeaveRequestRepository leaveRequests, LeaveRequestDayRepository leaveRequestDays,
            LeavePromoSettingService settings, DocumentService documents, Clock clock) {
        this.settings = settings;
        this.documents = documents;
        this.notices = notices;
        this.rates = rates;
        this.annual = annual;
        this.employees = employees;
        this.workHours = workHours;
        this.leaveRequests = leaveRequests;
        this.leaveRequestDays = leaveRequestDays;
        this.clock = clock;
    }

    /** 촉진 묶음(같은 트랙·사용기간 마지막 날). unused 는 원장 기준 미사용 일수. */
    record Batch(Track track, LocalDate useEndDate, LocalDate firstGrantDate, LeaveDays unused, Schedule schedule) {
    }

    /** 한 사원의 촉진 대상과 통지 상태(본인 또는 전체 조회 권한). */
    @Transactional(readOnly = true)
    public List<TargetView> forEmployee(AuthUser user, long empId) {
        if (!user.isSelf(empId) && !user.has(Permission.EMP_READ_ALL)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "다른 사원의 연차 사용 촉진 통지를 볼 권한이 없어요", List.of());
        }
        String enterCd = user.enterCd();
        Employee e = employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        LocalDate today = today();
        List<NoticeRow> rows = notices.findByEmp(enterCd, empId);
        return targets(enterCd, e, today, rows, true);
    }

    /**
     * 법인 재직자 전체의 촉진 대상(인사담당). overdueOnly 이면 통지 기한이 지났는데 통지하지 않은 묶음만(미통지자 목록).
     * 회사 설정(#303)으로 촉진 제도를 쓰지 않으면 빈 목록, 1년 미만 미적용·대상자 조건 밖이면 1차 촉구 전 묶음을 뺀다
     * (이미 1차 촉구를 보낸 묶음은 2차 지정 통보까지 마칠 수 있게 남긴다).
     */
    @Transactional(readOnly = true)
    public List<TargetView> targets(AuthUser user, boolean overdueOnly) {
        requireHr(user, Permission.EMP_READ_ALL);
        String enterCd = user.enterCd();
        LocalDate today = today();
        LeavePromoSettingService.Setting setting = settings.current(enterCd, today);
        if (!setting.enabled()) {
            return List.of();
        }
        LeavePromoSettingService.Coverage coverage = settings.coverage(enterCd, setting, today);
        Map<Long, List<NoticeRow>> byEmp = new HashMap<>();
        for (NoticeRow r : notices.findFrom(enterCd, today)) {
            byEmp.computeIfAbsent(r.empId(), k -> new ArrayList<>()).add(r);
        }
        List<TargetView> out = new ArrayList<>();
        for (Employee e : employees.findByEnterCdAndRetireDateIsNullOrderByEmpNoAsc(enterCd)) {
            for (TargetView t : targets(enterCd, e, today, byEmp.getOrDefault(e.getEmpId(), List.of()), false)) {
                if (t.firstNotice() == null &&!coverage.covers(e.getEmpId(), Track.valueOf(t.track()))) {
                    continue;
                }
                if (!overdueOnly || t.overdue() != null) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    /** 1차 촉구 또는 2차 지정 통보 발송(인사담당). 통지문과 발송 당시 기한·미사용 일수를 남긴다. */
    @Transactional
    public NoticeView send(AuthUser user, SendRequest req) {
        requireHr(user, Permission.EMP_WRITE);
        String enterCd = user.enterCd();
        long empId = req.empId();
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        LocalDate today = today();
        LeavePromoSettingService.Setting setting = settings.current(enterCd, today);
        if (!setting.enabled()) {
            throw AttendanceException.conflict("연차 사용 촉진 제도를 쓰지 않도록 설정돼 있어요(설정 탭에서 켤 수 있어요)");
        }
        Batch b = batches(enterCd, empId, today).stream()
                .filter(x -> x.track() == req.track() && x.useEndDate().equals(req.useEndDate()))
                .findFirst()
                .orElseThrow(() -> AttendanceException.badRequest("촉진 대상 연차가 아니에요(사용기간·구분을 확인해 주세요)"));
        if (b.unused().signum() <= 0) {
            throw AttendanceException.badRequest("미사용 연차가 없어 촉진 통지를 보낼 필요가 없어요");
        }
        Schedule s = b.schedule();
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL));
        NoticeRow row;
        List<LocalDate> dates = List.of();
        if (req.stage() == Stage.FIRST) {
            if (!settings.coverage(enterCd, setting, today).covers(empId, b.track())) {
                throw AttendanceException.badRequest("회사 설정의 연차 사용 촉진 적용 대상이 아니에요");
            }
            // 근로기준법 제61조 제1항 제1호·제2항 제1호: 정해진 기간 안에 서면 촉구해야 한다.
            if (today.isBefore(s.firstNoticeFrom()) || today.isAfter(s.firstNoticeTo())) {
                throw AttendanceException.badRequest("1차 촉구는 " + s.firstNoticeFrom() + "부터 " + s.firstNoticeTo()
                        + "까지 보낼 수 있어요");
            }
            row = new NoticeRow(null, empId, b.track().name(), b.useEndDate(), Stage.FIRST.name(),
                    b.unused().numerator(), b.unused().denominator(), s.firstNoticeFrom(), s.firstNoticeTo(),
                    firstText(e, b), req.deliveryMethod().name(), now, user.loginId(), null, null, null, null);
        } else {
            NoticeRow first = notices.findOne(enterCd, empId, b.track().name(), b.useEndDate(), Stage.FIRST.name())
                    .orElseThrow(() -> AttendanceException.conflict("1차 촉구를 먼저 보내야 해요"));
            // 근로기준법 제61조 제1항 제2호: 촉구를 받은 때부터 10일 이내에 통보하지 않으면 사용자가 지정해 통보
            if (first.receivedAt() == null) {
                throw AttendanceException.conflict("1차 촉구의 수신 확인이 없어요");
            }
            if (first.planSubmittedAt() != null) {
                throw AttendanceException.conflict("사원이 사용 시기를 제출해 2차 지정 통보가 필요 없어요");
            }
            if (!today.isAfter(first.replyDeadline())) {
                throw AttendanceException.conflict("사원의 사용 시기 제출 기한(" + first.replyDeadline() + ")이 지나야 해요");
            }
            if (today.isAfter(s.secondNoticeDeadline())) {
                throw AttendanceException.badRequest("2차 지정 통보 기한(" + s.secondNoticeDeadline() + ")이 지났어요");
            }
            dates = checkDates(req.useDates(), today, b.useEndDate(), b.unused());
            checkWorkdays(enterCd, empId, dates);
            checkExistingLeave(enterCd, empId, dates);
            checkExistingPlan(enterCd, empId, dates);
            row = new NoticeRow(null, empId, b.track().name(), b.useEndDate(), Stage.SECOND.name(),
                    b.unused().numerator(), b.unused().denominator(), null, s.secondNoticeDeadline(),
                    secondText(e, b, dates), req.deliveryMethod().name(), now, user.loginId(), null, null, null, null);
        }
        try {
            notices.insert(enterCd, row);
        } catch (DuplicateKeyException ex) {
            throw AttendanceException.conflict("이미 보낸 통지예요");
        }
        NoticeRow saved = notices.findOne(enterCd, empId, row.track(), row.useEndDate(), row.stage()).orElseThrow();
        for (LocalDate d : dates) {
            notices.insertDate(enterCd, saved.noticeId(), d);
        }
        if (req.stage() == Stage.FIRST) {
            archive(enterCd, saved.noticeId(), empId, DocKind.LEAVE_PROMO_FIRST, setting.firstTemplateId(),
                    firstFields(b), user.loginId());
        } else {
            archive(enterCd, saved.noticeId(), empId, DocKind.LEAVE_PROMO_SECOND, setting.secondTemplateId(),
                    secondFields(b, dates), user.loginId());
        }
        return view(enterCd, saved);
    }

    /**
     * 통지문 PDF 를 회사 설정의 양식(없으면 사용 중·기본 양식)으로 만들어 문서 발급 기록(doc_issue)에 보관하고 통지에 연결한다(#303).
     * 근로기준법 제61조: 촉구·지정 통보는 서면이어야 하므로 발송 당시 통지문 원본을 보존한다. 같은 트랜잭션이라 PDF 를
     * 만들지 못하면 통지도 남지 않는다.
     */
    private void archive(String enterCd, long noticeId, long empId, DocKind kind, Long templateId,
            Map<String, Object> fields, String actor) {
        try {
            long issueId = documents.issueLeavePromoNotice(enterCd, kind, templateId, empId, fields, actor).issueId();
            notices.setDocIssue(enterCd, noticeId, issueId);
        } catch (DocumentException e) {
            throw new AttendanceException(e.status(), e.getMessage(), List.of());
        }
    }

    /** 1차 통지문 양식 치환 값({@link DocKind#LEAVE_PROMO_FIRST}). 회신 일수·기한은 legal_rate 로 계산한 일정 그대로. */
    static Map<String, Object> firstFields(Batch b) {
        Schedule s = b.schedule();
        Map<String, Object> m = new HashMap<>();
        m.put("promo.useEndDate", b.useEndDate());
        m.put("promo.unusedDays", b.unused().toString());
        m.put("promo.replyDays", s.replyDays());
        m.put("promo.secondDeadline", s.secondNoticeDeadline());
        m.put("promo.noticeFrom", s.firstNoticeFrom());
        m.put("promo.noticeTo", s.firstNoticeTo());
        return m;
    }

    /** 2차 통지문 양식 치환 값({@link DocKind#LEAVE_PROMO_SECOND}). */
    static Map<String, Object> secondFields(Batch b, List<LocalDate> dates) {
        Map<String, Object> m = new HashMap<>();
        m.put("promo.useEndDate", b.useEndDate());
        m.put("promo.unusedDays", b.unused().toString());
        m.put("promo.useDates", String.join(", ", dates.stream().map(LocalDate::toString).toList()));
        return m;
    }

    /**
     * 통지문 PDF 보관본(#303). 본인 또는 전체 조회 권한. 다른 법인 통지·보관본이 없는 통지(양식 연결 전 통지)는 404.
     */
    @Transactional(readOnly = true)
    public DocumentService.Download noticePdf(AuthUser user, long noticeId) {
        String enterCd = user.enterCd();
        NoticeRow n = notices.findNotice(enterCd, noticeId)
                .orElseThrow(() -> AttendanceException.notFound("통지가 없어요: " + noticeId));
        if (!user.isSelf(n.empId()) && !user.has(Permission.EMP_READ_ALL)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "다른 사원의 연차 사용 촉진 통지를 볼 권한이 없어요", List.of());
        }
        long issueId = notices.findDocIssue(enterCd, noticeId)
                .orElseThrow(() -> AttendanceException.notFound("이 통지에는 보관된 통지문 PDF 가 없어요(양식 연결 전 통지)"));
        try {
            return documents.download(enterCd, issueId);
        } catch (DocumentException e) {
            throw new AttendanceException(e.status(), e.getMessage(), List.of());
        }
    }

    /**
     * 자동 발송(#303, 설정 발송 방식 AUTO): 1차 촉구를 전자 통지로 남긴다. 설정·적용 대상 검사는 배치가 한다.
     * 같은 묶음을 이미 보냈으면 DuplicateKeyException(중복 발송 없음).
     *
     * @return 새 통지 ID
     */
    @Transactional
    public long sendFirstAuto(String enterCd, long empId, Track track, LocalDate useEndDate, String actor) {
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        LocalDate today = today();
        Batch b = batches(enterCd, empId, today).stream()
                .filter(x -> x.track() == track && x.useEndDate().equals(useEndDate))
                .findFirst()
                .orElseThrow(() -> AttendanceException.conflict("촉진 대상 연차가 아니에요"));
        if (b.unused().signum() <= 0) {
            throw AttendanceException.conflict("미사용 연차가 없어요");
        }
        Schedule s = b.schedule();
        // 근로기준법 제61조 제1항 제1호·제2항 제1호: 정해진 기간 안에 촉구해야 한다(전자 통지도 통지문을 서면으로 보존).
        if (today.isBefore(s.firstNoticeFrom()) || today.isAfter(s.firstNoticeTo())) {
            throw AttendanceException.conflict("1차 촉구 기간(" + s.firstNoticeFrom() + "~" + s.firstNoticeTo() + ")이 아니에요");
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL));
        NoticeRow row = new NoticeRow(null, empId, b.track().name(), b.useEndDate(), Stage.FIRST.name(),
                b.unused().numerator(), b.unused().denominator(), s.firstNoticeFrom(), s.firstNoticeTo(),
                firstText(e, b), DeliveryMethod.ELECTRONIC.name(), now, actor, null, null, null, null);
        notices.insert(enterCd, row);
        long noticeId = notices.findOne(enterCd, empId, row.track(), row.useEndDate(), row.stage()).orElseThrow()
                .noticeId();
        archive(enterCd, noticeId, empId, DocKind.LEAVE_PROMO_FIRST, settings.current(enterCd, today).firstTemplateId(),
                firstFields(b), actor);
        return noticeId;
    }

    /** 2차 지정 통보 날짜 초안. 담당자가 확인·수정해 {@link #send}로 보낸다(자동 확정 금지). */
    public record DraftView(long empId, String track, LocalDate useEndDate, String unusedDays, List<LocalDate> dates) {
    }

    /**
     * 설정의 2차 날짜 규칙이 EVEN_DRAFT 일 때, 내일부터 사용기간 마지막 날까지의 소정근로일 중 이미 휴가·지정일이 아닌 날에
     * 미사용 일수(일 단위 올림, {@link #checkDates}와 같은 기준)를 고르게 나눈 초안(#303).
     */
    @Transactional(readOnly = true)
    public DraftView secondDraft(AuthUser user, long empId, Track track, LocalDate useEndDate) {
        requireHr(user, Permission.EMP_WRITE);
        String enterCd = user.enterCd();
        employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        LocalDate today = today();
        LeavePromoSettingService.Setting setting = settings.current(enterCd, today);
        if (!setting.enabled()) {
            throw AttendanceException.conflict("연차 사용 촉진 제도를 쓰지 않도록 설정돼 있어요");
        }
        if (setting.secondDateRule() != LeavePromoSettingService.SecondDateRule.EVEN_DRAFT) {
            throw AttendanceException.conflict("2차 지정 날짜는 담당자가 직접 정하도록 설정돼 있어요");
        }
        Batch b = batches(enterCd, empId, today).stream()
                .filter(x -> x.track() == track && x.useEndDate().equals(useEndDate))
                .findFirst()
                .orElseThrow(() -> AttendanceException.badRequest("촉진 대상 연차가 아니에요(사용기간·구분을 확인해 주세요)"));
        if (b.unused().signum() <= 0) {
            throw AttendanceException.badRequest("미사용 연차가 없어요");
        }
        LocalDate from = today.plusDays(1);
        if (from.isAfter(useEndDate)) {
            throw AttendanceException.conflict("남은 사용기간이 없어 초안을 만들 수 없어요");
        }
        long need = Math.floorDiv(b.unused().numerator() + b.unused().denominator() - 1, b.unused().denominator());
        Set<LocalDate> taken = new java.util.HashSet<>(notices.findPlannedDates(enterCd, empId, from, useEndDate));
        List<LeaveRequest> overlapping = leaveRequests.findOverlapping(enterCd, List.of(empId),
                Set.of(LeaveRequest.Status.IN_PROGRESS, LeaveRequest.Status.APPROVED), from, useEndDate);
        if (!overlapping.isEmpty()) {
            leaveRequestDays.findDays(enterCd, overlapping.stream().map(LeaveRequest::getRequestId).toList(), from,
                    useEndDate).forEach(d -> taken.add(d.getLeaveDate()));
        }
        List<LocalDate> candidates = workHours.scheduledDays(enterCd, empId, from, useEndDate).stream()
                .filter(d -> d.patternAssigned() && d.kind() == DayKind.WORKDAY && !taken.contains(d.date()))
                .map(WorkHoursService.ScheduledDay::date)
                .sorted()
                .toList();
        if (candidates.size() < need) {
            throw AttendanceException.conflict("남은 소정근로일(" + candidates.size() + "일)이 미사용 일수보다 적어요. 직접 정해 주세요");
        }
        return new DraftView(empId, track.name(), useEndDate, b.unused().toString(), evenly(candidates, need));
    }

    /** 후보 n개에서 k개를 고르게(각 구간 가운데). n >= k 이면 서로 다른 날짜가 된다. */
    static List<LocalDate> evenly(List<LocalDate> candidates, long k) {
        int n = candidates.size();
        List<LocalDate> out = new ArrayList<>();
        for (long i = 0; i < k; i++) {
            out.add(candidates.get((int) ((2 * i + 1) * n / (2 * k))));
        }
        return out;
    }

    /**
     * 수신 확인. 서면은 인사담당이 수령일을, 전자 통지는 사원 본인이 화면에서 확인한다.
     * 1차 촉구는 받은 날로 사원의 사용 시기 제출 기한을 정한다(받은 날 불산입, 민법 제157조).
     */
    @Transactional
    public NoticeView receive(AuthUser user, long noticeId, ReceiptRequest req) {
        String enterCd = user.enterCd();
        NoticeRow n = notices.findByIdForUpdate(enterCd, noticeId)
                .orElseThrow(() -> AttendanceException.notFound("통지가 없어요: " + noticeId));
        LocalDate today = today();
        LocalDateTime receivedAt;
        if (DeliveryMethod.PAPER.name().equals(n.deliveryMethod())) {
            requireHr(user, Permission.EMP_WRITE);
            LocalDate d = req == null ? null : req.receivedDate();
            if (d == null) {
                throw AttendanceException.badRequest("서면 통지는 수령일을 적어 주세요");
            }
            if (d.isBefore(n.sentAt().toLocalDate()) || d.isAfter(today)) {
                throw AttendanceException.badRequest("수령일은 발송일부터 오늘 사이여야 해요");
            }
            receivedAt = d.atStartOfDay();
        } else {
            if (!user.isSelf(n.empId())) {
                throw new AttendanceException(HttpStatus.FORBIDDEN, "전자 통지는 받은 사원 본인만 수신 확인할 수 있어요",
                        List.of());
            }
            receivedAt = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL));
        }
        LocalDate replyDeadline = null;
        if (Stage.FIRST.name().equals(n.stage())) {
            replyDeadline = batchOf(enterCd, n, today).schedule().replyDeadline(receivedAt.toLocalDate());
        }
        if (notices.markReceived(enterCd, noticeId, receivedAt, user.loginId(), replyDeadline) == 0) {
            throw AttendanceException.conflict("이미 수신 확인한 통지예요");
        }
        return view(enterCd, notices.findNotice(enterCd, noticeId).orElseThrow());
    }

    /** 사원이 1차 촉구에 대해 미사용 연차의 사용 시기를 제출한다(근로기준법 제61조 제1항 제1호). */
    @Transactional
    public NoticeView submitPlan(AuthUser user, long noticeId, PlanRequest req) {
        String enterCd = user.enterCd();
        NoticeRow n = notices.findByIdForUpdate(enterCd, noticeId)
                .orElseThrow(() -> AttendanceException.notFound("통지가 없어요: " + noticeId));
        if (!user.isSelf(n.empId())) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "통지를 받은 사원 본인만 사용 시기를 제출할 수 있어요", List.of());
        }
        if (!Stage.FIRST.name().equals(n.stage())) {
            throw AttendanceException.badRequest("사용 시기는 1차 촉구에 대해서만 제출해요");
        }
        if (n.receivedAt() == null) {
            throw AttendanceException.conflict("통지를 먼저 수신 확인해 주세요");
        }
        if (n.planSubmittedAt() != null) {
            throw AttendanceException.conflict("이미 사용 시기를 제출했어요");
        }
        LocalDate today = today();
        if (today.isAfter(n.replyDeadline())) {
            throw AttendanceException.conflict("사용 시기 제출 기한(" + n.replyDeadline() + ")이 지났어요");
        }
        // 기존 연차 신청 승인과 같은 사원 행 잠금으로 직렬화한 뒤 잔여분을 다시 계산한다.
        employees.findForUpdate(enterCd, n.empId())
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + n.empId()));
        // 발송 당시 미사용 일수는 통지 이력으로 보존하되, 회신 후 이미 사용한 연차를 다시 지정하지 않도록
        // 제출 시점 원장의 현재 미사용 일수를 기준으로 사용 시기를 검사한다.
        LeaveDays currentUnused = batchOf(enterCd, n, today).unused();
        List<LocalDate> dates = checkDates(req.useDates(), today, n.useEndDate(), currentUnused);
        checkWorkdays(enterCd, n.empId(), dates);
        checkExistingLeave(enterCd, n.empId(), dates);
        checkExistingPlan(enterCd, n.empId(), dates);
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL));
        if (notices.markPlanSubmitted(enterCd, noticeId, now) == 0) {
            throw AttendanceException.conflict("이미 사용 시기를 제출했어요");
        }
        for (LocalDate d : dates) {
            notices.insertDate(enterCd, noticeId, d);
        }
        return view(enterCd, notices.findNotice(enterCd, noticeId).orElseThrow());
    }

    /** 원장 발생분을 촉진 묶음으로. 사용기간이 오늘 전에 끝났거나 촉진 대상이 아닌 발생분(부칙 제2조)은 뺀다. */
    List<Batch> batches(String enterCd, long empId, LocalDate today) {
        record Key(Track track, LocalDate useEnd) {
        }
        Map<Key, LocalDate> firstGrant = new HashMap<>();
        Map<Key, LeaveDays> unused = new HashMap<>();
        for (Pool p : annual.ledgerPools(enterCd, empId)) {
            if (p.lastUsableDate.isBefore(today)) {
                continue;
            }
            WorkerType type = MONTHLY_FIRST_YEAR.equals(p.accrualKind) ? WorkerType.UNDER_ONE_YEAR
                    : WorkerType.ONE_YEAR_OR_MORE;
            Optional<Track> track = rates.trackOf(type, p.grantDate, p.lastUsableDate);
            if (track.isEmpty()) {
                continue;
            }
            Key k = new Key(track.get(), p.lastUsableDate);
            firstGrant.merge(k, p.grantDate, (a, c) -> a.isBefore(c) ? a : c);
            unused.merge(k, p.remaining, LeaveDays::plus);
        }
        List<Batch> out = new ArrayList<>();
        for (Map.Entry<Key, LocalDate> en : firstGrant.entrySet()) {
            Key k = en.getKey();
            rates.scheduleOf(k.track(), en.getValue(), k.useEnd()).ifPresent(s ->
                    out.add(new Batch(k.track(), k.useEnd(), en.getValue(), unused.get(k), s)));
        }
        out.sort((a, c) -> a.useEndDate().equals(c.useEndDate()) ? a.track().compareTo(c.track())
                : a.useEndDate().compareTo(c.useEndDate()));
        return out;
    }

    private List<TargetView> targets(String enterCd, Employee e, LocalDate today, List<NoticeRow> rows,
            boolean withDates) {
        Map<String, NoticeRow> byKey = new HashMap<>();
        for (NoticeRow r : rows) {
            byKey.put(r.track() + "|" + r.useEndDate() + "|" + r.stage(), r);
        }
        List<TargetView> out = new ArrayList<>();
        for (Batch b : batches(enterCd, e.getEmpId(), today)) {
            String key = b.track() + "|" + b.useEndDate() + "|";
            NoticeRow first = byKey.get(key + Stage.FIRST);
            NoticeRow second = byKey.get(key + Stage.SECOND);
            if (b.unused().signum() <= 0 && first == null) {
                continue;
            }
            Schedule s = b.schedule();
            // 제61조 제1항 제2호: 회신 기한까지 제출이 없으면 2차 지정 통보가 필요하다.
            boolean secondRequired = b.unused().signum() > 0 && first != null && first.planSubmittedAt() == null
                    && first.replyDeadline() != null && today.isAfter(first.replyDeadline());
            String overdue = null;
            if (first == null && today.isAfter(s.firstNoticeTo())) {
                overdue = FIRST_NOT_SENT;
            } else if (secondRequired && second == null && today.isAfter(s.secondNoticeDeadline())) {
                overdue = SECOND_NOT_SENT;
            }
            out.add(new TargetView(e.getEmpId(), e.getEmpNo(), e.getName(), b.track().name(), b.useEndDate(),
                    b.unused().toString(), s.firstNoticeFrom(), s.firstNoticeTo(), s.secondNoticeDeadline(),
                    first == null ? null : view(enterCd, first, withDates),
                    second == null ? null : view(enterCd, second, withDates), secondRequired, overdue));
        }
        return out;
    }

    /** 사용 시기 날짜 검사: 중복 없이 오늘~사용기간 마지막 날, 미사용 일수 전부(일 단위 올림). */
    static List<LocalDate> checkDates(List<LocalDate> raw, LocalDate today, LocalDate useEnd, LeaveDays unused) {
        if (raw == null || raw.isEmpty()) {
            throw AttendanceException.badRequest("사용 시기(날짜)를 하나 이상 정해 주세요");
        }
        TreeSet<LocalDate> set = new TreeSet<>();
        for (LocalDate d : raw) {
            if (d == null || d.isBefore(today) || d.isAfter(useEnd)) {
                throw AttendanceException.badRequest("사용 시기는 오늘부터 " + useEnd + " 사이로 정해 주세요");
            }
            if (!set.add(d)) {
                throw AttendanceException.badRequest("같은 날짜를 두 번 넣었어요: " + d);
            }
        }
        long maxDays = Math.floorDiv(unused.numerator() + unused.denominator() - 1, unused.denominator());
        if (set.size() != maxDays) {
            throw AttendanceException.badRequest("미사용 연차 " + unused + "일의 사용 시기를 모두 정해 주세요(" + maxDays + "일)");
        }
        return List.copyOf(set);
    }

    /** 실제 휴가 신청과 동일하게 근무유형이 배정된 소정근로일만 사용 시기로 인정한다. */
    private void checkWorkdays(String enterCd, long empId, List<LocalDate> dates) {
        Map<LocalDate, WorkHoursService.ScheduledDay> schedule = new HashMap<>();
        workHours.scheduledDays(enterCd, empId, dates.getFirst(), dates.getLast())
                .forEach(d -> schedule.put(d.date(), d));
        for (LocalDate date : dates) {
            WorkHoursService.ScheduledDay day = schedule.get(date);
            if (day == null || !day.patternAssigned()) {
                throw AttendanceException.conflict(date + "에 배정된 근무유형이 없어 사용 시기를 정할 수 없어요");
            }
            if (day.kind() != DayKind.WORKDAY) {
                throw AttendanceException.badRequest(date + "은 소정근로일이 아니어서 연차 사용 시기로 정할 수 없어요");
            }
        }
    }

    /** 결재 중이거나 승인된 기존 휴가일은 미사용 연차의 새 사용 시기로 중복 인정하지 않는다. */
    private void checkExistingLeave(String enterCd, long empId, List<LocalDate> dates) {
        List<LeaveRequest> overlapping = leaveRequests.findOverlapping(enterCd, List.of(empId),
                Set.of(LeaveRequest.Status.IN_PROGRESS, LeaveRequest.Status.APPROVED), dates.getFirst(),
                dates.getLast());
        if (overlapping.isEmpty()) {
            return;
        }
        Set<LocalDate> submitted = Set.copyOf(dates);
        for (LeaveRequestDay day : leaveRequestDays.findDays(enterCd,
                overlapping.stream().map(LeaveRequest::getRequestId).toList(), dates.getFirst(), dates.getLast())) {
            if (submitted.contains(day.getLeaveDate())) {
                throw AttendanceException.conflict(day.getLeaveDate() + "에 결재 중이거나 승인된 휴가가 있어요");
            }
        }
    }

    /** 다른 촉진 묶음에서 제출 완료했거나 회사가 지정한 날짜를 다시 사용 시기로 정하지 않는다. */
    private void checkExistingPlan(String enterCd, long empId, List<LocalDate> dates) {
        Set<LocalDate> submitted = Set.copyOf(dates);
        for (LocalDate date : notices.findPlannedDates(enterCd, empId, dates.getFirst(), dates.getLast())) {
            if (submitted.contains(date)) {
                throw AttendanceException.conflict(date + "은 다른 연차 사용촉진 계획에서 이미 정한 사용 시기예요");
            }
        }
    }

    /** 통지의 촉진 묶음(기준값은 그 묶음 첫 발생일 기준). 사용기간이 이미 끝났으면 처리하지 않는다. */
    private Batch batchOf(String enterCd, NoticeRow n, LocalDate today) {
        return batches(enterCd, n.empId(), today).stream()
                .filter(b -> b.track().name().equals(n.track()) && b.useEndDate().equals(n.useEndDate()))
                .findFirst()
                .orElseThrow(() -> AttendanceException.conflict("사용기간이 끝난 연차의 통지예요"));
    }

    private NoticeView view(String enterCd, NoticeRow n) {
        return view(enterCd, n, true);
    }

    private NoticeView view(String enterCd, NoticeRow n, boolean withDates) {
        return new NoticeView(n.noticeId(), n.empId(), n.track(), n.useEndDate(), n.stage(),
                new LeaveDays(n.unusedDaysNum(), n.unusedDaysDen()).toString(), n.deadlineFrom(), n.deadlineTo(),
                n.noticeText(), n.deliveryMethod(), PunchDtos.seoul(n.sentAt()), n.sentBy(),
                PunchDtos.seoul(n.receivedAt()), n.receiptRecordedBy(), n.replyDeadline(),
                PunchDtos.seoul(n.planSubmittedAt()), withDates ? notices.findDates(enterCd, n.noticeId()) : List.of());
    }

    static String firstText(Employee e, Batch b) {
        Schedule s = b.schedule();
        return "[연차 유급휴가 사용 촉진 1차 통지]\n"
                + e.getName() + " 님, 사용기간이 " + b.useEndDate() + "에 끝나는 연차 유급휴가 중 사용하지 않은 일수는 "
                + b.unused() + "일입니다.\n"
                + "근로기준법 제61조에 따라 이 통지를 받은 날의 다음 날부터 " + s.replyDays()
                + "일 이내에 사용하지 않은 휴가의 사용 시기를 정하여 회사에 알려 주시기 바랍니다.\n"
                + "기한까지 알려 주지 않으면 회사가 " + s.secondNoticeDeadline() + "까지 사용 시기를 정하여 서면으로 알려 드립니다.";
    }

    static String secondText(Employee e, Batch b, List<LocalDate> dates) {
        StringBuilder sb = new StringBuilder("[연차 유급휴가 사용 시기 지정 통보(2차)]\n")
                .append(e.getName()).append(" 님, 1차 촉구에 대해 사용 시기를 알려 주지 않아 근로기준법 제61조에 따라 ")
                .append("사용기간이 ").append(b.useEndDate()).append("에 끝나는 미사용 연차 ").append(b.unused())
                .append("일의 사용 시기를 다음과 같이 정하여 알려 드립니다.\n");
        sb.append(String.join(", ", dates.stream().map(LocalDate::toString).toList()));
        return sb.toString();
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(PunchDtos.SEOUL));
    }

    private static void requireHr(AuthUser user, Permission p) {
        if (!user.has(p)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "연차 사용 촉진 통지를 관리할 권한이 없어요", List.of());
        }
    }
}
