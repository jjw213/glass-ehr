package com.glassehr.support;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.AuthUserResolver;
import com.glassehr.auth.SupportContext;
import com.glassehr.auth.SupportSessionGate;
import com.glassehr.auth.TenantUnavailableException;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.support.SupportLoginSessionRepository.NewRow;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 사용자 지원 전환 시작·재검사·종료(#197, docs/support-login-design.md 1·2장).
 * <ul>
 *   <li>대상자는 관리자 <b>현재 법인</b>(세션)에서만 찾는다. 다른 고객사·다른 법인 사용자는 없는 사용자와 같은 404.</li>
 *   <li>사유 필수(앞뒤 공백 제외 5~500자). 허용 조건은 {@link SupportLoginPolicy}.</li>
 *   <li>전환 중 매 요청마다 만료·관리자 권한·대상자 권한·금지 대상을 다시 본다. 깨지면 그 자리에서 끝내고(EXPIRED·
 *       ROLE_CHANGED) 요청은 실행하지 않는다. 만료된 요청을 관리자 권한으로 대신 실행하지 않는다(2.4).</li>
 * </ul>
 * 30분은 저장소 주인이 정한 운영값(법정 수치 아님): {@code glassehr.support-login.max-minutes}. 연장 없음.
 * 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준: 접근 권한 통제와 접속기록(관리자·대상자 모두 남김).
 */
@Service
public class SupportLoginService implements SupportSessionGate {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final int MIN_REASON = 5;
    static final int MAX_REASON = 500;
    static final int MAX_CANDIDATES = 20;
    /** 이름·사번이 맞는 계정을 이만큼 읽어 권한 조건으로 거른다. */
    static final int CANDIDATE_SCAN = 100;

    public static final String END_MANUAL = "MANUAL";
    public static final String END_EXPIRED = "EXPIRED";
    public static final String END_LOGOUT = "LOGOUT";
    public static final String END_ROLE_CHANGED = "ROLE_CHANGED";

    /** 시작 결과. */
    public record Started(long supportId, String subjectLoginId, String subjectName, LocalDateTime expiresAt) {
    }

    /** 대상자 후보. */
    public record Candidate(String loginId, long empId, String empNo, String name) {
    }

    private static final Logger log = LoggerFactory.getLogger(SupportLoginService.class);

    private final AuthUserResolver resolver;
    private final SupportLoginSessionRepository sessions;
    private final EmployeeRepository employees;
    private final SupportLoginNotifier notifier;
    private final int maxMinutes;
    private final Clock clock;

    @Autowired
    public SupportLoginService(AuthUserResolver resolver, SupportLoginSessionRepository sessions, EmployeeRepository employees,
            SupportLoginNotifier notifier, @Value("${glassehr.support-login.max-minutes:30}") int maxMinutes) {
        this(resolver, sessions, employees, notifier, maxMinutes, Clock.system(SEOUL));
    }

    SupportLoginService(AuthUserResolver resolver, SupportLoginSessionRepository sessions, EmployeeRepository employees,
            SupportLoginNotifier notifier, int maxMinutes, Clock clock) {
        if (maxMinutes < 1) {
            throw new IllegalArgumentException("glassehr.support-login.max-minutes 는 1 이상이어야 해요");
        }
        this.resolver = resolver;
        this.sessions = sessions;
        this.employees = employees;
        this.notifier = notifier;
        this.maxMinutes = maxMinutes;
        this.clock = clock;
    }

    /** 지금 시각(서울). */
    LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    /**
     * 전환 시작. 권한(USER_SUPPORT_LOGIN)은 API 가 이미 검사했다.
     *
     * @throws SupportLoginException 400 사유·대상 없음, 404 대상자 없음(다른 고객사 포함), 403 허용 조건 위반, 409 진행 중 전환 있음
     */
    @Transactional
    public Started start(AuthUser actor, String subjectLoginId, String reason, String clientIp) {
        if (actor.support() != null) {
            throw new SupportLoginException(HttpStatus.CONFLICT, "이미 다른 사용자로 보는 중이에요");
        }
        String why = reason == null ? "" : reason.strip();
        if (why.length() < MIN_REASON) {
            throw new SupportLoginException(HttpStatus.BAD_REQUEST, "전환 사유를 " + MIN_REASON + "자 이상 적어 주세요");
        }
        if (why.length() > MAX_REASON) {
            throw new SupportLoginException(HttpStatus.BAD_REQUEST, "전환 사유는 " + MAX_REASON + "자까지 적을 수 있어요");
        }
        if (subjectLoginId == null || subjectLoginId.isBlank()) {
            throw new SupportLoginException(HttpStatus.BAD_REQUEST, "전환할 사용자를 골라 주세요");
        }
        // 고객사·법인은 세션(관리자 현재 법인)에서만. 다른 고객사 사용자는 존재 여부를 숨기려고 404(1.4).
        AuthUser subject = resolveSubject(actor.enterCd(), subjectLoginId.strip(), clientIp)
                .filter(s -> actor.tenantId().equals(s.tenantId()))
                .orElseThrow(() -> new SupportLoginException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없어요"));
        Optional<Employee> subjectEmp = employeeOf(subject);
        Optional<SupportLoginPolicy.Denial> denial = SupportLoginPolicy.check(actor, subject, retired(subjectEmp));
        if (denial.isPresent()) {
            throw new SupportLoginException(HttpStatus.FORBIDDEN, SupportLoginPolicy.message(denial.get()));
        }
        String actorName = employeeOf(actor).map(Employee::getName).orElse(actor.loginId());
        String subjectName = subjectEmp.map(Employee::getName).orElse(subject.loginId());
        LocalDateTime started = now();
        LocalDateTime expires = started.plusMinutes(maxMinutes);
        long id;
        try {
            id = sessions.insert(new NewRow(actor.tenantId(), subject.enterCd(), actor.loginId(), actor.homeEnterCd(),
                    actor.empId(), actorName, subject.loginId(), subject.empId(), subjectName,
                    SupportLoginPolicy.codes(actor.permissions()), SupportLoginPolicy.codes(subject.permissions()), why,
                    started, expires, clientIp));
        } catch (DuplicateKeyException e) {
            // 다른 브라우저 세션에서 이미 전환 중(관리자당 진행 중 전환 하나, 2.1).
            throw new SupportLoginException(HttpStatus.CONFLICT, "이미 다른 사용자로 보는 중이에요");
        }
        // 대상자 접속 여부와 상관없이 시작 즉시 1:1 대화방에 알린다(5.2). 같은 트랜잭션이라 못 넣으면 시작하지 않는다.
        sessions.find(subject.enterCd(), id).ifPresent(notifier::notifyStart);
        return new Started(id, subject.loginId(), subjectName, expires);
    }

    @Override
    @Transactional
    public Optional<AuthUser> subjectFor(AuthUser actor, long supportId, String clientIp) {
        Optional<Row> found = sessions.find(actor.enterCd(), supportId);
        if (found.isEmpty() || found.get().endedAt() != null) {
            return Optional.empty();
        }
        Row row = found.get();
        // 다른 관리자의 전환 표시는 쓰지 않는다(끝내지도 않는다).
        if (!row.actorLoginId().equals(actor.loginId()) || !row.actorEnterCd().equals(actor.homeEnterCd())
                || !row.tenantId().equals(actor.tenantId())) {
            return Optional.empty();
        }
        LocalDateTime now = now();
        if (!now.isBefore(row.expiresAt())) {
            endAndNotify(row.enterCd(), supportId, END_EXPIRED, now);
            return Optional.empty();
        }
        // 관리자와 대상자의 현재 역할·권한·계정 상태를 다시 읽어 시작 조건을 재검사한다(1.2, 2.2 3번).
        Optional<AuthUser> subject = actor.enterCd().equals(row.enterCd())
                ? resolveSubject(row.enterCd(), row.subjectLoginId(), clientIp) : Optional.empty();
        if (subject.isEmpty() || subject.get().empId() == null || subject.get().empId() != row.subjectEmpId()
                || SupportLoginPolicy.check(actor, subject.get(), retired(employeeOf(subject.get()))).isPresent()) {
            endAndNotify(row.enterCd(), supportId, END_ROLE_CHANGED, now);
            return Optional.empty();
        }
        return Optional.of(subject.get().withSupport(new SupportContext(supportId, row.actorLoginId(), row.actorEmpId(),
                row.actorName(), row.subjectName(), row.expiresAt())));
    }

    @Override
    @Transactional
    public void end(String enterCd, long supportId, String endReason) {
        endAndNotify(enterCd, supportId, endReason, now());
    }

    /** 요청 없이 만료된 전환을 끝낸다(6장 예약 작업). 이번에 끝냈으면 true. */
    @Transactional
    public boolean expire(String enterCd, long supportId) {
        return endAndNotify(enterCd, supportId, END_EXPIRED, now());
    }

    /**
     * 종료 알림이 빠진 전환에 다시 알린다(6장 — 알림 실패 재시도). 실패하면 기록만 남기고 다음 주기에 다시 한다.
     *
     * @return 이번에 넣었으면 true
     */
    public boolean retryNotice(String enterCd, long supportId) {
        try {
            return notifier.notifyEnd(enterCd, supportId);
        } catch (RuntimeException e) {
            log.warn("지원 전환 종료 알림 실패(support_id={}): {}: {}", supportId, e.getClass().getSimpleName(), e.getMessage());
            return false;
        }
    }

    /**
     * 전환을 끝내고, 이번 호출이 끝냈을 때만(여러 서버·경로가 겹쳐도 한 번) 종료 알림을 보낸다(6장).
     * 알림은 종료가 커밋된 뒤 새 트랜잭션에서 넣는다. 알림이 실패해도 종료는 유지되고, 예약 작업이 다시 시도한다.
     */
    private boolean endAndNotify(String enterCd, long supportId, String endReason, LocalDateTime now) {
        if (!sessions.end(enterCd, supportId, endReason, now)) {
            return false;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    retryNotice(enterCd, supportId);
                }
            });
        } else {
            retryNotice(enterCd, supportId);
        }
        return true;
    }

    /** 1장 조건을 통과하는 대상자 검색(이름·사번, 최대 20명). */
    @Transactional(readOnly = true)
    public List<Candidate> candidates(AuthUser actor, String q, String clientIp) {
        String query = q == null ? "" : q.strip();
        if (query.isEmpty()) {
            throw new SupportLoginException(HttpStatus.BAD_REQUEST, "이름이나 사번을 입력해 주세요");
        }
        List<Candidate> out = new ArrayList<>();
        for (var c : sessions.searchCandidates(actor.enterCd(), query, CANDIDATE_SCAN)) {
            Optional<AuthUser> s = resolveSubject(actor.enterCd(), c.loginId(), clientIp);
            // 검색 SQL 이 재직·사원 연결을 이미 걸렀다.
            if (s.isPresent() && SupportLoginPolicy.check(actor, s.get(), false).isEmpty()) {
                out.add(new Candidate(c.loginId(), c.empId(), c.empNo(), c.name()));
                if (out.size() >= MAX_CANDIDATES) {
                    break;
                }
            }
        }
        return out;
    }

    private Optional<AuthUser> resolveSubject(String enterCd, String loginId, String clientIp) {
        try {
            return resolver.resolve(enterCd, loginId, enterCd, clientIp);
        } catch (TenantUnavailableException e) {
            return Optional.empty();
        }
    }

    private Optional<Employee> employeeOf(AuthUser u) {
        return u.empId() == null ? Optional.empty() : employees.findByEnterCdAndEmpId(u.homeEnterCd(), u.empId());
    }

    /** 사원을 찾을 수 없거나 퇴사면 true(1.3). */
    private static boolean retired(Optional<Employee> e) {
        return e.isEmpty() || "RETIRED".equals(e.get().getEmpStatus());
    }
}
