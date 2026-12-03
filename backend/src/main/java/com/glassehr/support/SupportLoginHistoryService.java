package com.glassehr.support;

import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogRepository;
import com.glassehr.employee.RrnAccessLog;
import com.glassehr.employee.RrnAccessLogRepository;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지원 전환 기록 조회(#199, docs/support-login-design.md 5.4).
 * <ul>
 *   <li>대상자 본인: 내가 대상자인 전환 목록과 전환별 작업 기록. 다른 사람의 전환은 없는 것과 같다(404).</li>
 *   <li>관리자(PRIVACY_LOG_READ): 현재 법인의 전체 전환 기록.</li>
 * </ul>
 * 작업 기록은 이미 마스킹해 저장한 요약(support_login_action)과 열람 기록(privacy_access_log·rrn_access_log 의
 * support_id 행)만 내보낸다. 개인정보 보호법 제29조·안전성 확보조치 기준(접속기록): 관리자·대상자를 함께 보인다.
 */
@Service
@Transactional(readOnly = true)
public class SupportLoginHistoryService {

    /** 대상자 목록에서 보여 주는 최대 전환 수(화면 성능용, 법령 기준값 아님). */
    static final int MAX_MINE = 200;
    /** 관리자 조회 한 번의 최대 행 수와 기간(일). 화면 성능용, 법령 기준값 아님. */
    static final int MAX_ROWS = 500;
    static final int MAX_DAYS = 366;

    /** 전환 한 번. endedAt 이 null 이면 진행 중. */
    public record SessionView(long supportId, String actorLoginId, String actorName, String subjectLoginId,
            String subjectName, String reason, LocalDateTime startedAt, LocalDateTime expiresAt, LocalDateTime endedAt,
            String endReason) {
        static SessionView of(Row r) {
            return new SessionView(r.supportId(), r.actorLoginId(), r.actorName(), r.subjectLoginId(), r.subjectName(),
                    r.reason(), r.startedAt(), r.expiresAt(), r.endedAt(), r.endReason());
        }
    }

    /** 데이터 변경 요청 한 건(마스킹된 요약만). */
    public record ActionView(LocalDateTime actedAt, String httpMethod, String apiPattern, String targetType,
            String targetId, String result, Integer httpStatus, String changeSummary) {
    }

    /** 민감정보 열람 한 건. source = PRIVACY 또는 RRN. */
    public record AccessView(LocalDateTime accessedAt, String source, String item, String action, Long targetEmpId,
            String result) {
    }

    public record Detail(SessionView session, List<ActionView> actions, List<AccessView> accesses) {
    }

    public record SessionPage(LocalDate from, LocalDate to, List<SessionView> rows, boolean truncated) {
    }

    private final SupportLoginSessionRepository sessions;
    private final SupportLoginActionRepository actions;
    private final PrivacyAccessLogRepository privacyLogs;
    private final RrnAccessLogRepository rrnLogs;

    public SupportLoginHistoryService(SupportLoginSessionRepository sessions, SupportLoginActionRepository actions,
            PrivacyAccessLogRepository privacyLogs, RrnAccessLogRepository rrnLogs) {
        this.sessions = sessions;
        this.actions = actions;
        this.privacyLogs = privacyLogs;
        this.rrnLogs = rrnLogs;
    }

    /** 대상자 본인의 전환 목록(최근 순). enterCd = 대상자 법인. */
    public List<SessionView> mine(String enterCd, String loginId) {
        return sessions.listBySubject(enterCd, loginId, MAX_MINE).stream().map(SessionView::of).toList();
    }

    /** 대상자 본인 전환의 작업 기록. 본인이 대상자가 아니면 empty(404). */
    public Optional<Detail> myDetail(String enterCd, String loginId, long supportId) {
        return sessions.find(enterCd, supportId).filter(r -> r.subjectLoginId().equals(loginId)).map(this::detail);
    }

    /** 관리자 전체 조회: 시작일이 [from, to](서울 날짜, 둘 다 포함)인 법인의 전환 기록. */
    public SessionPage search(String enterCd, LocalDate from, LocalDate to, String actorLoginId, String subjectLoginId) {
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("끝 날짜가 시작 날짜보다 빨라요");
        }
        if (from.plusDays(MAX_DAYS).isBefore(to)) {
            throw new IllegalArgumentException("한 번에 " + MAX_DAYS + "일까지만 조회할 수 있어요");
        }
        List<SessionView> rows = sessions.search(enterCd, from.atStartOfDay(), to.plusDays(1).atStartOfDay(),
                blankToNull(actorLoginId), blankToNull(subjectLoginId), MAX_ROWS + 1).stream().map(SessionView::of)
                .toList();
        boolean truncated = rows.size() > MAX_ROWS;
        return new SessionPage(from, to, truncated ? rows.subList(0, MAX_ROWS) : rows, truncated);
    }

    /** 관리자 상세. 법인이 다르면 empty(404). */
    public Optional<Detail> detail(String enterCd, long supportId) {
        return sessions.find(enterCd, supportId).map(this::detail);
    }

    private Detail detail(Row r) {
        List<ActionView> acts = actions.findByEnterCdAndSupportIdOrderByActionIdAsc(r.enterCd(), r.supportId()).stream()
                .map(a -> new ActionView(a.getActedAt(), a.getHttpMethod(), a.getApiPattern(), a.getTargetType(),
                        a.getTargetId(), a.getResult().name(), a.getHttpStatus(), a.getChangeSummary()))
                .toList();
        List<AccessView> accesses = new ArrayList<>();
        for (PrivacyAccessLog l : privacyLogs.findByEnterCdAndSupportIdOrderByAccessedAtAsc(r.enterCd(), r.supportId())) {
            accesses.add(new AccessView(l.getAccessedAt(), "PRIVACY", l.getItem().name(), l.getAction().name(),
                    l.getTargetEmpId(), l.getResult().name()));
        }
        for (RrnAccessLog l : rrnLogs.findByEnterCdAndSupportIdOrderByAccessedAtAsc(r.enterCd(), r.supportId())) {
            accesses.add(new AccessView(l.getAccessedAt(), "RRN", PrivacyAccessLog.Item.RRN.name(),
                    PrivacyAccessLog.Action.VIEW.name(), l.getEmpId(), l.getResult().name()));
        }
        accesses.sort(Comparator.comparing(AccessView::accessedAt));
        return new Detail(SessionView.of(r), acts, accesses);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
