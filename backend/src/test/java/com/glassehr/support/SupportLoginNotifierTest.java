package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.message.MessageRepository;
import com.glassehr.support.SupportLoginSessionRepository.ActionCount;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 지원 전환 대상자 알림(#200, docs/support-login-design.md 5.1·5.2·6장). 본문 형식, 관리자–대상자 1:1 방에 관리자 이름으로
 * 넣는지(답장이 관리자에게 가도록), 종료 알림 한 번만, 다른 법인 관리자 전환은 메신저에 넣지 않는지 본다.
 */
class SupportLoginNotifierTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 2, 14, 3);

    private MessageRepository messages;
    private SupportLoginSessionRepository sessions;
    private SupportLoginNotifier notifier;

    private static Row row(String actorEnterCd, LocalDateTime ended, String endReason) {
        return new Row(4821L, "T001", "C001", "boss", actorEnterCd, 1L, "김관리", "emp1", 5L, "사원예시",
                "휴가 신청 오류 확인 요청", T0, T0.plusMinutes(30), ended, endReason);
    }

    @BeforeEach
    void setUp() {
        messages = mock(MessageRepository.class);
        sessions = mock(SupportLoginSessionRepository.class);
        notifier = new SupportLoginNotifier(messages, sessions);
        when(messages.findOrCreateDirectThread("C001", 1L, 5L)).thenReturn(30L);
        when(messages.insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(), anyString(), anyLong()))
                .thenReturn(900L);
    }

    @Test
    void 시작_알림은_관리자_이름_시각_사유를_관리자와_대상자_1대1_방에_관리자가_보낸_것으로() {
        assertThat(notifier.notifyStart(row("C001", null, null))).isTrue();
        verify(messages).insertSystemMessage("C001", 30L, 1L,
                "[지원 전환 시작] 김관리 관리자가 지원을 위해 내 계정 화면을 보기 시작했어요.\n"
                        + "시간: 2026-12-02 14:03 · 사유: 휴가 신청 오류 확인 요청",
                T0, SupportLoginNotifier.KIND_START, 4821L);
    }

    @Test
    void 종료_알림은_시각_종료_방식_사유_작업_요약_접속_기록_링크() {
        Row ended = row("C001", T0.plusMinutes(18), SupportLoginService.END_MANUAL);
        when(sessions.claimNotice("C001", 4821L)).thenReturn(true);
        when(sessions.find("C001", 4821L)).thenReturn(Optional.of(ended));
        when(sessions.actionCounts("C001", 4821L)).thenReturn(List.of(new ActionCount("APPOINTMENT", "SUCCESS", 1),
                new ActionCount("EMPLOYEE", "SUCCESS", 1), new ActionCount(null, "BLOCKED", 2)));
        when(sessions.privacyCounts("C001", 4821L)).thenReturn(List.of(new ActionCount("EMP_PERSONAL", null, 1)));

        assertThat(notifier.notifyEnd("C001", 4821L)).isTrue();
        verify(messages).insertSystemMessage("C001", 30L, 1L,
                "[지원 전환 종료] 김관리 관리자가 내 계정 화면 보기를 마쳤어요.\n"
                        + "시간: 2026-12-02 14:03 ~ 14:21 (18분, 직접 종료) · 사유: 휴가 신청 오류 확인 요청\n"
                        + "한 작업: 데이터 변경 2건(발령 1, 사원 정보 1), 민감정보 열람 1건(인적사항), 막힌 시도 2건\n"
                        + "자세히 보기: /me/account-access/4821",
                T0.plusMinutes(18), SupportLoginNotifier.KIND_END, 4821L);
        verify(sessions).setNotice("C001", 4821L, 900L);
    }

    @Test
    void 만료_종료는_분_경과_자동_종료로_적고_날짜가_바뀌면_종료_날짜도_적는다() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 2, 23, 50);
        Row r = new Row(7L, "T001", "C001", "boss", "C001", 1L, "김관리", "emp1", 5L, "사원예시", "야간 근태 확인 요청", start,
                start.plusMinutes(30), start.plusMinutes(30), SupportLoginService.END_EXPIRED);
        String body = SupportLoginNotifier.endBody(r, List.of(), List.of());
        assertThat(body).contains("시간: 2026-12-02 23:50 ~ 2026-12-03 00:20 (30분, 30분 경과 자동 종료)")
                .contains("한 작업: 데이터 변경 0건, 민감정보 열람 0건, 막힌 시도 0건");
    }

    @Test
    void 이미_알렸거나_다른_경로가_먼저_잡았으면_다시_넣지_않는다() {
        when(sessions.claimNotice("C001", 4821L)).thenReturn(false);
        assertThat(notifier.notifyEnd("C001", 4821L)).isFalse();
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(), anyString(),
                anyLong());
        verify(sessions, never()).setNotice(anyString(), anyLong(), anyLong());
    }

    @Test
    void 다른_법인_관리자의_전환은_1대1_방을_만들_수_없어_메신저에_넣지_않는다() {
        assertThat(notifier.notifyStart(row("C002", null, null))).isFalse();
        verify(messages, never()).findOrCreateDirectThread(anyString(), anyLong(), anyLong());
    }

    @Test
    void 본문은_1000자를_넘지_않는다() {
        Row r = new Row(7L, "T001", "C001", "boss", "C001", 1L, "김관리", "emp1", 5L, "사원예시", "가".repeat(1500), T0,
                T0.plusMinutes(30), T0.plusMinutes(1), SupportLoginService.END_LOGOUT);
        assertThat(SupportLoginNotifier.startBody(r).codePointCount(0, SupportLoginNotifier.startBody(r).length()))
                .isEqualTo(SupportLoginNotifier.MAX_BODY);
        assertThat(SupportLoginNotifier.endBody(r, List.of(), List.of())).hasSizeLessThanOrEqualTo(SupportLoginNotifier.MAX_BODY);
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(), eq("USER"),
                anyLong());
    }
}
