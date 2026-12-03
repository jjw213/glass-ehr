package com.glassehr.support;

import com.glassehr.message.MessageRepository;
import com.glassehr.support.SupportLoginSessionRepository.ActionCount;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지원 전환 대상자 알림(#200, docs/support-login-design.md 5.1·5.2·6장).
 * 관리자–대상자 1:1 대화방에 시스템 메시지(msg_kind ≠ USER, 보낸 사람 = 관리자)를 넣는다. 대상자가 그 방에서 답장하면
 * 그대로 관리자에게 간다. 고객사가 메신저 모듈을 구독하지 않아도 넣는다(기록 성격, 5.1).
 * 시스템 메시지는 이 클래스만 넣고, 수정·삭제 API 는 없다.
 * 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준: 정보주체(대상자)에게 접속 사실과 작업 요약을 알린다(값은 넣지 않는다).
 */
@Service
public class SupportLoginNotifier {

    public static final String KIND_START = "SUPPORT_LOGIN_START";
    public static final String KIND_END = "SUPPORT_LOGIN_END";

    /** msg_message.body VARCHAR2(1000 CHAR). 법정 수치가 아니다. */
    static final int MAX_BODY = 1000;

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private static final Map<String, String> END_REASONS = Map.of(
            SupportLoginService.END_MANUAL, "직접 종료",
            SupportLoginService.END_LOGOUT, "로그아웃",
            SupportLoginService.END_ROLE_CHANGED, "권한 변경",
            "SESSION_LOST", "세션 끊김");
    /** 작업 기록 대상 종류(SupportActionContext·SupportActionRecorder) 표시 이름. 모르는 종류는 '기타'. */
    private static final Map<String, String> TARGETS = Map.of("EMPLOYEE", "사원 정보", "DEPT", "부서", "APPOINTMENT", "발령");
    /** privacy_access_log.item_code(V013) 표시 이름. */
    private static final Map<String, String> ITEMS = Map.of("EMP_PERSONAL", "인적사항", "EMP_LIST", "사원 목록",
            "RRN", "주민등록번호");

    private final MessageRepository messages;
    private final SupportLoginSessionRepository sessions;

    public SupportLoginNotifier(MessageRepository messages, SupportLoginSessionRepository sessions) {
        this.messages = messages;
        this.sessions = sessions;
    }

    /**
     * 시작 알림. 전환 시작과 같은 트랜잭션(알림을 못 넣으면 시작도 하지 않는다, 5.2 "시작 즉시").
     *
     * @return 넣었으면 true. 관리자가 다른 법인 소속이면(그룹 관리자의 법인 전환) 1:1 방을 만들 수 없어 넣지 않는다
     *         ({@link #directPossible}).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean notifyStart(Row row) {
        if (!directPossible(row)) {
            return false;
        }
        long thread = messages.findOrCreateDirectThread(row.enterCd(), row.actorEmpId(), row.subjectEmpId());
        messages.insertSystemMessage(row.enterCd(), thread, row.actorEmpId(), startBody(row), row.startedAt(), KIND_START,
                row.supportId());
        return true;
    }

    /**
     * 관리자–대상자 1:1 대화방을 만들 수 있는가. 메신저 대화방·참여자는 법인 단위(V040 복합 FK)라 관리자 사원이
     * 대상자 법인 소속일 때만 된다. 다른 법인 관리자의 전환은 메신저 알림 없이 계정 접속 기록·로그인 팝업(설계 5.3·5.4)으로만
     * 알린다. {@link SupportLoginSessionRepository#claimNotice}·{@code findUnnoticed}도 같은 조건으로 거른다.
     */
    static boolean directPossible(Row row) {
        return row.enterCd().equals(row.actorEnterCd());
    }

    /**
     * 종료 알림(직접 종료·만료·로그아웃·권한 변경 모두). 종료를 확정한 트랜잭션이 커밋된 뒤 새 트랜잭션에서 부른다.
     * 끝났고 알림이 아직 없을 때만 한 건 넣고 {@code notice_message_id}를 같은 트랜잭션에서 채운다(6장 중복 방지).
     *
     * @return 이번에 넣었으면 true
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean notifyEnd(String enterCd, long supportId) {
        if (!sessions.claimNotice(enterCd, supportId)) {
            return false;
        }
        Row row = sessions.find(enterCd, supportId).orElseThrow();
        long thread = messages.findOrCreateDirectThread(row.enterCd(), row.actorEmpId(), row.subjectEmpId());
        String body = endBody(row, sessions.actionCounts(enterCd, supportId), sessions.privacyCounts(enterCd, supportId));
        long id = messages.insertSystemMessage(row.enterCd(), thread, row.actorEmpId(), body, row.endedAt(), KIND_END,
                supportId);
        sessions.setNotice(enterCd, supportId, id);
        return true;
    }

    static String startBody(Row r) {
        return cut("[지원 전환 시작] " + r.actorName() + " 관리자가 지원을 위해 내 계정 화면을 보기 시작했어요.\n"
                + "시간: " + r.startedAt().format(DATE_TIME) + " · 사유: " + r.reason());
    }

    static String endBody(Row r, List<ActionCount> actions, List<ActionCount> privacy) {
        LocalDateTime s = r.startedAt();
        LocalDateTime e = r.endedAt();
        String endText = s.toLocalDate().equals(e.toLocalDate()) ? e.format(TIME) : e.format(DATE_TIME);
        long minutes = Duration.between(s, e).toMinutes();
        Map<String, Integer> changes = new LinkedHashMap<>();
        int changed = 0;
        int failed = 0;
        int blocked = 0;
        for (ActionCount a : actions) {
            switch (a.result()) {
                case "SUCCESS" -> {
                    changed += a.count();
                    changes.merge(TARGETS.getOrDefault(a.targetType() == null ? "" : a.targetType(), "기타"), a.count(),
                            Integer::sum);
                }
                case "BLOCKED" -> blocked += a.count();
                default -> failed += a.count();
            }
        }
        // 열람은 설계 5.2 예시대로 항목 이름만 적는다(예: "민감정보 열람 1건(인적사항)").
        Set<String> views = new LinkedHashSet<>();
        int viewed = 0;
        for (ActionCount p : privacy) {
            viewed += p.count();
            views.add(ITEMS.getOrDefault(p.targetType(), "기타"));
        }
        StringBuilder done = new StringBuilder("데이터 변경 ").append(changed).append("건").append(detail(changes))
                .append(", 민감정보 열람 ").append(viewed).append("건")
                .append(views.isEmpty() ? "" : "(" + String.join(", ", views) + ")");
        if (failed > 0) {
            done.append(", 실패한 요청 ").append(failed).append("건");
        }
        done.append(", 막힌 시도 ").append(blocked).append("건");
        return cut("[지원 전환 종료] " + r.actorName() + " 관리자가 내 계정 화면 보기를 마쳤어요.\n"
                + "시간: " + s.format(DATE_TIME) + " ~ " + endText + " (" + minutes + "분, " + endReason(r) + ") · 사유: "
                + r.reason() + "\n"
                + "한 작업: " + done + "\n"
                + "자세히 보기: /me/account-access/" + r.supportId());
    }

    /** 종료 방식 표시. 만료는 시작~만료 시각 차이(운영값 glassehr.support-login.max-minutes)로 적는다. */
    private static String endReason(Row r) {
        if (SupportLoginService.END_EXPIRED.equals(r.endReason())) {
            return Duration.between(r.startedAt(), r.expiresAt()).toMinutes() + "분 경과 자동 종료";
        }
        return END_REASONS.getOrDefault(r.endReason(), "종료");
    }

    private static String detail(Map<String, Integer> counts) {
        if (counts.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder("(");
        counts.forEach((k, v) -> b.append(b.length() > 1 ? ", " : "").append(k).append(' ').append(v));
        return b.append(')').toString();
    }

    /** 본문 1000자 제한(문자 수). 사유가 길면 끝을 자른다. */
    private static String cut(String s) {
        if (s.codePointCount(0, s.length()) <= MAX_BODY) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, MAX_BODY - 1)) + "…";
    }
}
