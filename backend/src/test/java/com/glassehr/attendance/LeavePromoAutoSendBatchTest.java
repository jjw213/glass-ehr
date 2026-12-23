package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeavePromotionMapper.NoticeRow;
import com.glassehr.attendance.AnnualLeavePromotionRules.Rates;
import com.glassehr.attendance.AnnualLeavePromotionRules.Schedule;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.AnnualLeavePromotionService.Batch;
import com.glassehr.attendance.LeavePromoSettingService.Coverage;
import com.glassehr.attendance.LeavePromoSettingService.SecondDateRule;
import com.glassehr.attendance.LeavePromoSettingService.SendMode;
import com.glassehr.attendance.LeavePromoSettingService.Setting;
import com.glassehr.attendance.LeavePromoSettingRepository.PendingAlert;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.AuthUserResolver;
import com.glassehr.auth.Permission;
import java.util.Optional;
import java.util.stream.IntStream;
import org.mockito.ArgumentCaptor;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterCompanyRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 연차 촉진 자동 발송 배치(#303): 기간 첫날 발송·중복 없음·기간 밖 미발송·설정·담당자 알림. 날짜·사원은 가짜 값(2099년).
 * 기한은 고정 스텁 기준값(흐름 테스트용, 법정 정답 아님)으로 계산한다.
 */
class LeavePromoAutoSendBatchTest {

    private static final String C = "C001";
    private static final long EMP = 5L;
    private static final LocalDate USE_END = LocalDate.of(2099, 12, 31);
    private static final Schedule S = AnnualLeavePromotionRules.schedule(Track.ONE_YEAR_OR_MORE, USE_END,
            new Rates(6, 10, 10, 2, null));
    private static final Batch B = new Batch(Track.ONE_YEAR_OR_MORE, USE_END, LocalDate.of(2099, 1, 1),
            LeaveDays.of(3), S);

    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AnnualLeavePromotionMapper notices = mock(AnnualLeavePromotionMapper.class);
    private final AnnualLeavePromotionService promotions = mock(AnnualLeavePromotionService.class);
    private final LeavePromoSettingService settings = mock(LeavePromoSettingService.class);
    private final LeavePromoSettingRepository repo = mock(LeavePromoSettingRepository.class);
    private final MessageRepository messages = mock(MessageRepository.class);
    private final ApproverResolver.Directory directory = mock(ApproverResolver.Directory.class);
    private final AuthUserResolver auth = mock(AuthUserResolver.class);
    private final List<PendingAlert> pending = List.of(new PendingAlert(1L, "E0005 가짜사원 — 기한"));
    private final Employee e = mock(Employee.class);

    @BeforeEach
    void setUp() {
        when(e.getEmpId()).thenReturn(EMP);
        account(10L, true);
        account(11L, true);
        when(employees.findByEnterCdAndRetireDateIsNullOrderByEmpNoAsc(C)).thenReturn(List.of(e));
        when(promotions.batches(eq(C), eq(EMP), any())).thenReturn(List.of(B));
        when(settings.coverage(eq(C), any(), any())).thenReturn(new Coverage(true, null));
        when(directory.activeWithRole(C, AuthUser.ROLE_HR)).thenReturn(Set.of(10L, 11L));
        when(messages.findOrCreateDirectThread(eq(C), anyLong(), anyLong())).thenReturn(700L);
        when(repo.insertAutoLog(eq(C), anyLong(), anyString(), any(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(1L);
        setting(true, SendMode.AUTO);
    }

    private void account(long id, boolean allowed) {
        String login = "test" + id;
        when(repo.activeLogin(C, id)).thenReturn(Optional.of(login));
        AuthUser user = mock(AuthUser.class);
        when(user.has(Permission.EMP_READ_ALL)).thenReturn(allowed);
        when(auth.resolve(C, login, C, null)).thenReturn(Optional.of(user));
    }

    private void setting(boolean enabled, SendMode mode) {
        when(settings.current(eq(C), any())).thenReturn(new Setting(LocalDate.of(2099, 1, 1), enabled, true, null,
                true, mode, SecondDateRule.EVEN_DRAFT, 7, null, null, "hr1", null));
    }

    private LeavePromoAutoSendBatch at(LocalDate day) {
        Clock clock = Clock.fixed(day.atTime(5, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant(),
                ZoneId.of("Asia/Seoul"));
        return new LeavePromoAutoSendBatch(mock(EnterCompanyRepository.class), employees, notices, promotions, settings,
                repo, messages, directory, auth, mock(PlatformTransactionManager.class), clock);
    }

    @Test
    void 자동_발송은_통지_가능_기간_첫날_1차_촉구를_보내고_기록한다() {
        LocalDate first = S.firstNoticeFrom();
        when(promotions.sendFirstAuto(C, EMP, Track.ONE_YEAR_OR_MORE, USE_END, "SYSTEM_AUTO")).thenReturn(91L);
        assertThat(at(first).run(C).sent()).isEqualTo(1);
        verify(promotions).sendFirstAuto(C, EMP, Track.ONE_YEAR_OR_MORE, USE_END, "SYSTEM_AUTO");
        verify(repo).insertAutoLog(eq(C), eq(EMP), eq("ONE_YEAR_OR_MORE"), eq(USE_END), eq("FIRST_SENT"), eq(first),
                eq(91L), anyString(), any());
    }

    @Test
    void 같은_묶음은_다시_보내지_않는다() {
        LocalDate first = S.firstNoticeFrom();
        // 이미 자동 발송 기록이 있거나
        when(repo.autoLogged(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST_SENT")).thenReturn(true);
        assertThat(at(first).run(C).sent()).isZero();
        // 이미 1차 통지가 있으면(담당자 수동 발송 포함) 보내지 않는다
        when(repo.autoLogged(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST_SENT")).thenReturn(false);
        when(notices.findFrom(eq(C), any())).thenReturn(List.of(new NoticeRow(91L, EMP, "ONE_YEAR_OR_MORE", USE_END,
                "FIRST", 3, 1, null, null, "", "PAPER", LocalDateTime.of(2099, 7, 1, 9, 0), "hr1", null, null, null,
                null)));
        assertThat(at(first.plusDays(1)).run(C).sent()).isZero();
        verify(promotions, never()).sendFirstAuto(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 동시에_보낸_통지와_겹치면_조용히_건너뛴다() {
        when(promotions.sendFirstAuto(C, EMP, Track.ONE_YEAR_OR_MORE, USE_END, "SYSTEM_AUTO"))
                .thenThrow(new DuplicateKeyException("uq"));
        assertThat(at(S.firstNoticeFrom()).run(C).sent()).isZero();
        verify(messages, never()).insertSystemMessage(any(), anyLong(), anyLong(), any(), any(), any(), anyLong());
    }

    @Test
    void 기간_밖이면_보내지_않는다() {
        assertThat(at(S.firstNoticeFrom().minusDays(1)).run(C).sent()).isZero();
        assertThat(at(S.firstNoticeTo().plusDays(1)).run(C).sent()).isZero();
        verify(promotions, never()).sendFirstAuto(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 제도를_끄거나_적용_대상이_아니거나_담당자_발송이면_자동_발송하지_않는다() {
        setting(false, SendMode.AUTO);
        assertThat(at(S.firstNoticeFrom()).run(C).sent()).isZero();
        setting(true, SendMode.AUTO);
        when(settings.coverage(eq(C), any(), any())).thenReturn(new Coverage(true, Set.of(99L)));
        assertThat(at(S.firstNoticeFrom()).run(C).sent()).isZero();
        when(settings.coverage(eq(C), any(), any())).thenReturn(new Coverage(true, null));
        setting(true, SendMode.MANUAL);
        assertThat(at(S.firstNoticeFrom()).run(C).sent()).isZero();
        verify(promotions, never()).sendFirstAuto(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 담당자_발송이면_기한_7일_전부터_담당자에게_한_통씩_알린다() {
        setting(true, SendMode.MANUAL);
        LocalDate to = S.firstNoticeTo();
        assertThat(at(to.minusDays(8)).run(C).alerts()).isZero();
        when(repo.lockPendingAlerts(C)).thenReturn(pending).thenReturn(List.of());
        assertThat(at(to.minusDays(7)).run(C).alerts()).isEqualTo(1);
        verify(repo).insertAutoLog(eq(C), eq(EMP), eq("ONE_YEAR_OR_MORE"), eq(USE_END), eq("FIRST_REMIND"), any(),
                any(), anyString(), any());
        // HR 두 명에게 각자 한 통(보내는 사람은 다른 HR)
        verify(messages, times(2)).insertSystemMessage(eq(C), eq(700L), anyLong(), contains("E0005 가짜사원"), any(),
                eq("LEAVE_PROMO_ALERT"), eq(1L));
        // 이미 알렸으면 다시 알리지 않는다
        when(repo.autoLogged(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST_REMIND")).thenReturn(true);
        assertThat(at(to.minusDays(6)).run(C).alerts()).isZero();
    }

    @Test
    void 발송_실패와_기준값_없음은_담당자에게_알린다() {
        when(promotions.sendFirstAuto(C, EMP, Track.ONE_YEAR_OR_MORE, USE_END, "SYSTEM_AUTO"))
                .thenThrow(AttendanceException.conflict("실패"));
        assertThat(at(S.firstNoticeFrom()).run(C).alerts()).isEqualTo(1);
        verify(repo).insertAutoLog(eq(C), eq(EMP), eq("ONE_YEAR_OR_MORE"), eq(USE_END), eq("FIRST_FAILED"), any(),
                any(), contains("실패"), any());

        when(promotions.batches(eq(C), eq(EMP), any())).thenThrow(mock(LegalRateException.class));
        LocalDate day = LocalDate.of(2099, 7, 15);
        assertThat(at(day).run(C).alerts()).isEqualTo(1);
        verify(repo).insertAutoLog(eq(C), eq(EMP), eq("ANY"), eq(LocalDate.of(2099, 7, 1)), eq("NO_RATE"), eq(day),
                any(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 자동_발송이면_2차_지정_통보가_가능해진_첫_실행에_담당자에게_초안_확인을_알리고_자동_확정하지_않는다(boolean excluded) {
        if (excluded) {
            when(settings.coverage(eq(C), any(), any())).thenReturn(new Coverage(true, Set.of(99L)));
        }
        LocalDate reply = S.firstNoticeTo().plusDays(10);
        when(notices.findFrom(eq(C), any())).thenReturn(List.of(new NoticeRow(91L, EMP, "ONE_YEAR_OR_MORE", USE_END,
                "FIRST", 3, 1, null, null, "", "ELECTRONIC", LocalDateTime.of(2099, 7, 1, 5, 0), "SYSTEM_AUTO",
                LocalDateTime.of(2099, 7, 2, 9, 0), "emp1", reply, null)));
        assertThat(at(reply).run(C).alerts()).isZero();
        assertThat(at(reply.plusDays(1)).run(C).alerts()).isEqualTo(1);
        verify(repo).insertAutoLog(eq(C), eq(EMP), eq("ONE_YEAR_OR_MORE"), eq(USE_END), eq("SECOND_REMIND"), any(),
                eq(91L), contains("균등 배분 초안"), any());
        verify(promotions, never()).send(any(), any());
    }

    @Test
    void 알림_기간은_기한_remindDays_전부터_기한_당일까지() {
        LocalDate d = LocalDate.of(2099, 7, 10);
        assertThat(LeavePromoAutoSendBatch.within(d.minusDays(7), d, 7)).isTrue();
        assertThat(LeavePromoAutoSendBatch.within(d, d, 7)).isTrue();
        assertThat(LeavePromoAutoSendBatch.within(d.plusDays(1), d, 7)).isFalse();
        assertThat(LeavePromoAutoSendBatch.within(d, d, 0)).isFalse();
    }

    @Test
    void 전사_조회_권한이_없는_HR과_부서장은_대화방에_참여하지_않는다() {
        when(repo.lockPendingAlerts(C)).thenReturn(pending);
        account(11L, false);
        account(12L, false);
        when(directory.deptOf(eq(C), eq(10L), any())).thenReturn(Optional.of(3L));
        when(directory.dept(eq(C), eq(3L), any())).thenReturn(Optional.of(new ApproverResolver.DeptInfo(12L, null)));
        var batch = at(USE_END);
        batch.run(C);
        verify(messages, never()).findOrCreateDirectThread(any(), anyLong(), anyLong());
        verify(repo, never()).markDelivered(any(), any(), any());
        account(12L, true);
        batch.run(C);
        verify(messages).findOrCreateDirectThread(C, 10L, 12L);
        verify(repo).markDelivered(eq(C), eq(pending), any());
    }

    @Test
    void 기한이_지나도_저장에_실패한_알림을_재시도한다() {
        when(repo.lockPendingAlerts(C)).thenReturn(pending);
        when(messages.insertSystemMessage(eq(C), anyLong(), anyLong(), any(), any(), any(), anyLong()))
                .thenThrow(new IllegalStateException()).thenReturn(42L);
        at(USE_END).run(C);
        verify(repo, never()).markDelivered(any(), any(), any());
        at(USE_END.plusDays(1)).run(C);
        verify(repo).markDelivered(eq(C), eq(pending), any());
    }

    @Test
    void 긴_알림은_제목과_줄바꿈까지_천자_이내로_나눠_모두_보낸다() {
        var rows = IntStream.rangeClosed(1, 30)
                .mapToObj(i -> new PendingAlert(i, "E0005 가짜사원 — 1차 촉구 기한 2099-07-10 (" + i + ")")).toList();
        when(repo.lockPendingAlerts(C)).thenReturn(rows);
        at(USE_END).run(C);
        var bodies = ArgumentCaptor.forClass(String.class);
        verify(messages, times(2)).insertSystemMessage(eq(C), anyLong(), eq(11L), bodies.capture(), any(), any(), anyLong());
        assertThat(bodies.getAllValues()).allSatisfy(body -> assertThat(body.length()).isLessThanOrEqualTo(1000));
        assertThat(bodies.getAllValues().stream().flatMap(body -> body.lines().skip(1)).toList())
                .containsExactlyElementsOf(rows.stream().map(row -> "- " + row.line()).toList());
    }
}
