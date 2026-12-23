package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.attendance.AnnualLeavePromotionMapper.DesignatedRow;
import com.glassehr.attendance.LeavePromoRefusalRepository.Row;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.message.MessageRepository;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 연차 촉진 지정일 출근 노무수령 거부 통지(#291, 근로기준법 제61조) 단위 테스트. */
class LeavePromoRefusalServiceTest {

    private static final String ENTER = "GLS";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);
    private static final LocalDateTime AT = DAY.atTime(8, 55);

    private AnnualLeavePromotionMapper promotions;
    private LeavePromoRefusalRepository refusals;
    private EmployeeRepository employees;
    private MessageRepository messages;
    private ApproverResolver.Directory directory;
    private LeavePromoRefusalService service;
    private LeavePromoSettingService settings;

    @BeforeEach
    void setUp() {
        promotions = mock(AnnualLeavePromotionMapper.class);
        refusals = mock(LeavePromoRefusalRepository.class);
        employees = mock(EmployeeRepository.class);
        messages = mock(MessageRepository.class);
        directory = mock(ApproverResolver.Directory.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-22T00:30:00Z"), PunchDtos.SEOUL);
        settings = mock(LeavePromoSettingService.class);
        when(settings.current(eq(ENTER), any())).thenReturn(LeavePromoSettingService.Setting.DEFAULT);
        service = new LeavePromoRefusalService(promotions, refusals, employees, mock(AttendancePunchRepository.class),
                messages, directory, settings, clock);
        when(directory.activeWithRole(ENTER, AuthUser.ROLE_HR)).thenReturn(Set.of(90L));
        when(messages.findOrCreateDirectThread(eq(ENTER), anyLong(), anyLong())).thenReturn(500L);
    }

    private void designate(long empId) {
        when(promotions.findDesignated(ENTER, empId, DAY)).thenReturn(List.of(new DesignatedRow(empId, 77L)));
    }

    private static Row saved(long id, long empId, String channel, LocalDateTime ack) {
        return new Row(id, empId, DAY, 77L, channel, "PUNCH".equals(channel) ? 1000L : null, AT, "u1",
                LeavePromoRefusalService.noticeText(DAY), ack);
    }

    @Test
    void 지정일_출근이면_통지를_남기고_관리자에게_알린다() {
        designate(1L);
        when(refusals.findOne(ENTER, 1L, DAY)).thenReturn(Optional.empty());
        when(refusals.insert(eq(ENTER), any())).thenReturn(Optional.of(11L));
        when(refusals.findByEnterCdAndId(ENTER, 11L)).thenReturn(Optional.of(saved(11L, 1L, "PUNCH", null)));

        var notice = service.onPunchIn(ENTER, 1L, "u1", DAY, AT, 1000L);

        assertThat(notice).isPresent();
        ArgumentCaptor<Row> row = ArgumentCaptor.forClass(Row.class);
        verify(refusals).insert(eq(ENTER), row.capture());
        assertThat(row.getValue().channel()).isEqualTo(LeavePromoRefusalService.CHANNEL_PUNCH);
        assertThat(row.getValue().punchId()).isEqualTo(1000L);
        assertThat(row.getValue().promoNoticeId()).isEqualTo(77L);
        assertThat(row.getValue().noticeText()).contains("근로를 제공받지 않습니다", "퇴근해 주세요");
        verify(messages).insertSystemMessage(eq(ENTER), eq(500L), eq(1L), anyString(), eq(AT),
                eq(LeavePromoRefusalService.MSG_KIND), eq(11L));
    }

    @Test
    void 같은_날_두_번째_출근은_다시_통지하지_않는다() {
        designate(1L);
        when(refusals.findOne(ENTER, 1L, DAY)).thenReturn(Optional.of(saved(11L, 1L, "PUNCH", null)));

        assertThat(service.onPunchIn(ENTER, 1L, "u1", DAY, AT.plusHours(1), 1001L)).isEmpty();
        verify(refusals, never()).insert(anyString(), any());
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(),
                anyString(), anyLong());
    }

    @Test
    void 동시_요청으로_유일키에_걸리면_통지_없이_끝난다() {
        designate(1L);
        when(refusals.findOne(ENTER, 1L, DAY)).thenReturn(Optional.empty());
        when(refusals.insert(eq(ENTER), any())).thenReturn(Optional.empty());

        assertThat(service.onPunchIn(ENTER, 1L, "u1", DAY, AT, 1000L)).isEmpty();
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(),
                anyString(), anyLong());
    }

    @Test
    void 지정일이_아닌_날은_통지하지_않는다() {
        when(promotions.findDesignated(ENTER, 1L, DAY)).thenReturn(List.of());

        assertThat(service.onPunchIn(ENTER, 1L, "u1", DAY, AT, 1000L)).isEmpty();
        verify(refusals, never()).insert(anyString(), any());
    }

    @Test
    void 확인은_한_번만_기록하고_남의_통지는_404() {
        AuthUser me = user(1L);
        when(refusals.findByEnterCdAndId(ENTER, 11L)).thenReturn(Optional.of(saved(11L, 1L, "PUNCH", null)));
        service.acknowledge(me, 11L);
        verify(refusals).acknowledge(eq(ENTER), eq(11L), eq(1L), any());

        LeavePromoRefusalRepository again = refusals;
        when(again.findByEnterCdAndId(ENTER, 12L)).thenReturn(Optional.of(saved(12L, 1L, "PUNCH", AT.plusMinutes(1))));
        service.acknowledge(me, 12L);
        verify(refusals, never()).acknowledge(eq(ENTER), eq(12L), anyLong(), any());

        assertThatThrownBy(() -> service.acknowledge(user(2L), 11L))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("찾을 수 없어요");
    }

    @Test
    void 회사_설정에서_노무수령_거부_통지를_끄면_타각에도_남기지_않고_수동_통지는_409() {
        designate(1L);
        when(settings.current(eq(ENTER), any())).thenReturn(new LeavePromoSettingService.Setting(DAY, true, true, null,
                false, LeavePromoSettingService.SendMode.MANUAL, LeavePromoSettingService.SecondDateRule.MANUAL_ONLY,
                7, null, null, "hr1", null));
        assertThat(service.onPunchIn(ENTER, 1L, "u1", DAY, AT, 1000L)).isEmpty();
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(mock(com.glassehr.employee.Employee.class)));
        assertThatThrownBy(() -> service.manual(user(90L), 1L)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
        verify(refusals, never()).insert(anyString(), any());
    }

    @Test
    void 수동_통지는_지정일이_아니면_거부하고_중복이면_409() {
        AuthUser hr = user(90L);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(mock(com.glassehr.employee.Employee.class)));
        when(promotions.findDesignated(ENTER, 1L, DAY)).thenReturn(List.of());
        assertThatThrownBy(() -> service.manual(hr, 1L)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("지정일이 아니에요");

        designate(1L);
        when(refusals.insert(eq(ENTER), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.manual(hr, 1L)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("이미 통지");
    }

    @Test
    void 통지_기록은_수정_삭제_메서드가_없다() {
        List<String> names = Arrays.stream(LeavePromoRefusalRepository.class.getDeclaredMethods())
                .filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers()))
                .map(Method::getName).toList();
        assertThat(names).noneMatch(n -> n.startsWith("update") || n.startsWith("delete") || n.startsWith("remove")
                || n.startsWith("save"));
        assertThat(names).contains("insert", "acknowledge");
    }

    private static AuthUser user(long empId) {
        return new AuthUser("T1", ENTER, ENTER, "u" + empId, empId, Set.of(AuthUser.ROLE_HR), Set.of(), Set.of(),
                "127.0.0.1");
    }
}
