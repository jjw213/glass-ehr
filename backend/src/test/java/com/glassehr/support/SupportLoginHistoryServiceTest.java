package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.PrivacyAccessLogRepository;
import com.glassehr.employee.RrnAccessLogRepository;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 지원 전환 기록 조회(#199, docs/support-login-design.md 5.4). 대상자는 자기 전환만 보고(남의 것은 empty = 404),
 * 관리자 조회는 기간 검사 후 법인 기록을 돌려준다.
 */
class SupportLoginHistoryServiceTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 3, 10, 0);

    private SupportLoginSessionRepository sessions;
    private SupportLoginActionRepository actions;
    private PrivacyAccessLogRepository privacyLogs;
    private RrnAccessLogRepository rrnLogs;
    private SupportLoginHistoryService service;

    private static Row row(long id, String subject) {
        return new Row(id, "T001", "C001", "boss", "C001", 1L, "예시관리자", subject, 5L, "예시사원", "급여 화면 문의 확인",
                T0, T0.plusMinutes(30), T0.plusMinutes(10), "MANUAL");
    }

    @BeforeEach
    void setUp() {
        sessions = mock(SupportLoginSessionRepository.class);
        actions = mock(SupportLoginActionRepository.class);
        privacyLogs = mock(PrivacyAccessLogRepository.class);
        rrnLogs = mock(RrnAccessLogRepository.class);
        service = new SupportLoginHistoryService(sessions, actions, privacyLogs, rrnLogs);
        when(actions.findByEnterCdAndSupportIdOrderByActionIdAsc("C001", 7L)).thenReturn(List.of());
        when(privacyLogs.findByEnterCdAndSupportIdOrderByAccessedAtAsc("C001", 7L)).thenReturn(List.of());
        when(rrnLogs.findByEnterCdAndSupportIdOrderByAccessedAtAsc("C001", 7L)).thenReturn(List.of());
    }

    @Test
    void 대상자는_자기_전환의_작업_기록만_본다() {
        when(sessions.find("C001", 7L)).thenReturn(Optional.of(row(7L, "emp1")));

        assertThat(service.myDetail("C001", "emp1", 7L)).hasValueSatisfying(d -> {
            assertThat(d.session().actorName()).isEqualTo("예시관리자");
            assertThat(d.session().reason()).isEqualTo("급여 화면 문의 확인");
        });
        assertThat(service.myDetail("C001", "emp2", 7L)).isEmpty();
    }

    @Test
    void 대상자_목록은_본인_로그인_아이디로만_조회한다() {
        when(sessions.listBySubject(eq("C001"), eq("emp1"), anyInt())).thenReturn(List.of(row(7L, "emp1")));

        assertThat(service.mine("C001", "emp1")).extracting(SupportLoginHistoryService.SessionView::supportId)
                .containsExactly(7L);
        verify(sessions).listBySubject("C001", "emp1", SupportLoginHistoryService.MAX_MINE);
    }

    @Test
    void 관리자_조회는_다른_법인_전환이면_empty() {
        when(sessions.find("C002", 7L)).thenReturn(Optional.empty());
        assertThat(service.detail("C002", 7L)).isEmpty();
    }

    @Test
    void 관리자_조회는_기간을_검사하고_끝_날짜를_포함한다() {
        LocalDate from = LocalDate.of(2026, 12, 1);
        LocalDate to = LocalDate.of(2026, 12, 3);
        when(sessions.search(eq("C001"), eq(from.atStartOfDay()), eq(LocalDate.of(2026, 12, 4).atStartOfDay()),
                isNull(), eq("emp1"), anyInt())).thenReturn(List.of(row(7L, "emp1")));

        SupportLoginHistoryService.SessionPage page = service.search("C001", from, to, " ", " emp1 ");
        assertThat(page.rows()).hasSize(1);
        assertThat(page.truncated()).isFalse();

        assertThatThrownBy(() -> service.search("C001", to, from, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.search("C001", from, from.plusDays(SupportLoginHistoryService.MAX_DAYS + 1),
                null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
