package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.glassehr.attendance.AnnualLeavePromotionRules.Rates;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursService.ScheduledDay;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.TestAuthUsers;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentDtos.IssueView;
import com.glassehr.document.DocumentException;
import com.glassehr.document.DocumentService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * 연차 사용 촉진 통지 서비스. 날짜·사원은 가짜 값(2099년). 기한 계산의 법정 정답은 AnnualLeavePromotionFixtureTest
 * (tests/legal-fixtures)에서 검증하고, 여기서는 고정 기준값 스텁으로 발송·수신·제출·미통지 판정 흐름만 본다.
 */
class AnnualLeavePromotionServiceTest {

    private static final String C = "C001";
    private static final long EMP = TestAuthUsers.EMP_EMP;
    /** 스텁 기준값(흐름 테스트용, 법정 정답 아님). */
    private static final Rates STUB = new Rates(6, 10, 10, 2, null);
    private static final LocalDate USE_END = LocalDate.of(2099, 12, 31);

    private final AnnualLeavePromotionMapper mapper = mock(AnnualLeavePromotionMapper.class);
    private final AnnualLeavePromotionLegalRates rates = mock(AnnualLeavePromotionLegalRates.class);
    private final AnnualLeaveUsage usage = mock(AnnualLeaveUsage.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final WorkHoursService workHours = mock(WorkHoursService.class);
    private final LeaveRequestRepository leaveRequests = mock(LeaveRequestRepository.class);
    private final LeaveRequestDayRepository leaveRequestDays = mock(LeaveRequestDayRepository.class);
    private final Employee employee = mock(Employee.class);
    private final LeavePromoSettingService settings = mock(LeavePromoSettingService.class);
    private final DocumentService documents = mock(DocumentService.class);
    private static final IssueView ISSUE = new IssueView(501L, "DOC-20990705-AAAA", 11L, 12L, "LEAVE_PROMO_FIRST",
            "연차 사용 촉진 1차 통지문", EMP, "E0005", "가짜사원", null, "0".repeat(64), "hr1",
            LocalDateTime.of(2099, 7, 5, 9, 0));

    private final AuthUser hr = TestAuthUsers.user("hr1", TestAuthUsers.HR_EMP, Set.of("HR", "EMPLOYEE"), Set.of(),
            "127.0.0.1");
    private final AuthUser self = TestAuthUsers.user("emp1", EMP, Set.of("EMPLOYEE"), Set.of(), "127.0.0.1");

    @BeforeEach
    void setUp() {
        when(employee.getEmpId()).thenReturn(EMP);
        when(employee.getEmpNo()).thenReturn("E0005");
        when(employee.getName()).thenReturn("가짜사원");
        when(employees.findByEnterCdAndEmpId(C, EMP)).thenReturn(Optional.of(employee));
        when(employees.findForUpdate(C, EMP)).thenReturn(Optional.of(employee));
        when(employees.findByEnterCdAndRetireDateIsNullOrderByEmpNoAsc(C)).thenReturn(List.of(employee));
        when(usage.ledgerPools(C, EMP)).thenAnswer(inv -> List.of(new Pool("HIRE_DATE", "ANNUAL",
                LocalDate.of(2099, 1, 1), USE_END, LeaveDays.of(15), LeaveDays.of(3))));
        when(rates.trackOf(any(), any(), any())).thenReturn(Optional.of(Track.ONE_YEAR_OR_MORE));
        when(rates.scheduleOf(eq(Track.ONE_YEAR_OR_MORE), any(), any())).thenAnswer(inv -> Optional.of(
                AnnualLeavePromotionRules.schedule(Track.ONE_YEAR_OR_MORE, inv.getArgument(2), STUB)));
        when(mapper.findDates(any(), anyLong())).thenReturn(List.of());
        when(documents.issueLeavePromoNotice(eq(C), any(), any(), anyLong(), any(), any())).thenReturn(ISSUE);
        when(settings.current(eq(C), any())).thenReturn(LeavePromoSettingService.Setting.DEFAULT);
        when(settings.coverage(eq(C), any(), any())).thenReturn(new LeavePromoSettingService.Coverage(true, null));
        when(workHours.scheduledDays(eq(C), eq(EMP), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            return from.datesUntil(to.plusDays(1)).map(d -> new ScheduledDay(d, DayKind.WORKDAY, true, 480)).toList();
        });
    }

    private AnnualLeavePromotionService at(int month, int day) {
        Clock clock = Clock.fixed(LocalDate.of(2099, month, day).atTime(9, 0).atZone(ZoneId.of("Asia/Seoul"))
                .toInstant(), ZoneId.of("Asia/Seoul"));
        return new AnnualLeavePromotionService(mapper, rates, usage, employees, workHours, leaveRequests,
                leaveRequestDays, settings, documents, clock);
    }

    /** 회사 설정(#303) 스텁: 기본은 Setting.DEFAULT(사용·1년 미만 적용·전체). */
    private void setting(boolean enabled, boolean underOneYear, java.util.Set<Long> emps) {
        setting(enabled, underOneYear, emps, LeavePromoSettingService.SecondDateRule.MANUAL_ONLY);
    }

    private void setting(boolean enabled, boolean underOneYear, java.util.Set<Long> emps,
            LeavePromoSettingService.SecondDateRule rule) {
        LeavePromoSettingService.Setting s = new LeavePromoSettingService.Setting(LocalDate.of(2099, 1, 1), enabled,
                underOneYear, null, true, LeavePromoSettingService.SendMode.MANUAL, rule, 7, null, null, "hr1", null);
        when(settings.current(eq(C), any())).thenReturn(s);
        when(settings.coverage(eq(C), eq(s), any())).thenReturn(new LeavePromoSettingService.Coverage(underOneYear,
                emps));
    }

    @Test
    void 균등_배분_초안은_내일부터_사용기간_끝까지_소정근로일에_미사용_일수만큼_고르게_고른다() {
        setting(true, true, null, LeavePromoSettingService.SecondDateRule.EVEN_DRAFT);
        // 12/2~12/31 소정근로일 30일 중 미사용 일수만큼: 서로 다른 날짜, 범위 안, 고르게
        AnnualLeavePromotionService.DraftView d = at(12, 1).secondDraft(hr, EMP, Track.ONE_YEAR_OR_MORE, USE_END);
        int need = Integer.parseInt(d.unusedDays());
        assertThat(d.dates()).hasSize(need).doesNotHaveDuplicates().isSorted()
                .allMatch(x -> !x.isBefore(LocalDate.of(2099, 12, 2)) && !x.isAfter(USE_END));
        assertThat(AnnualLeavePromotionService.evenly(LocalDate.of(2099, 12, 2).datesUntil(USE_END.plusDays(1))
                .toList(), 3)).containsExactly(LocalDate.of(2099, 12, 7), LocalDate.of(2099, 12, 17),
                LocalDate.of(2099, 12, 27));
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 초안은_담당자_지정만_설정이면_409_일반_사원은_403() {
        assertThatThrownBy(() -> at(12, 20).secondDraft(hr, EMP, Track.ONE_YEAR_OR_MORE, USE_END))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
        assertThatThrownBy(() -> at(12, 20).secondDraft(self, EMP, Track.ONE_YEAR_OR_MORE, USE_END))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN));
    }

    @Test
    void 자동_1차_촉구는_기간_안에서만_전자_통지로_남긴다() {
        // 스텁 기준값: 6개월 전 기준 10일 → 7/1~7/10
        when(mapper.findOne(eq(C), eq(EMP), eq("ONE_YEAR_OR_MORE"), eq(USE_END), eq("FIRST"))).thenReturn(Optional.of(
                new NoticeRow(91L, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST", 3, 1, null, null, "", "ELECTRONIC",
                        LocalDateTime.of(2099, 7, 1, 5, 0), "SYSTEM_AUTO", null, null, null, null)));
        assertThat(at(7, 1).sendFirstAuto(C, EMP, Track.ONE_YEAR_OR_MORE, USE_END, "SYSTEM_AUTO")).isEqualTo(91L);
        ArgumentCaptor<NoticeRow> row = ArgumentCaptor.forClass(NoticeRow.class);
        verify(mapper).insert(eq(C), row.capture());
        assertThat(row.getValue().deliveryMethod()).isEqualTo("ELECTRONIC");
        assertThat(row.getValue().sentBy()).isEqualTo("SYSTEM_AUTO");
        // 자동 발송도 통지문 PDF 를 만들어 보관한다
        verify(documents).issueLeavePromoNotice(eq(C), eq(DocKind.LEAVE_PROMO_FIRST), any(), eq(EMP), any(),
                eq("SYSTEM_AUTO"));
        verify(mapper).setDocIssue(C, 91L, 501L);
        assertThatThrownBy(() -> at(6, 30).sendFirstAuto(C, EMP, Track.ONE_YEAR_OR_MORE, USE_END, "SYSTEM_AUTO"))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 고르게_고르기는_후보가_딱_맞으면_전부() {
        List<LocalDate> c = List.of(LocalDate.of(2099, 1, 2), LocalDate.of(2099, 1, 3));
        assertThat(AnnualLeavePromotionService.evenly(c, 2)).containsExactlyElementsOf(c);
    }

    @Test
    void 촉진_제도를_끄면_대상_목록이_비고_발송은_409() {
        setting(false, true, null);
        AnnualLeavePromotionService svc = at(7, 5);
        assertThat(svc.targets(hr, false)).isEmpty();
        assertThatThrownBy(() -> svc.send(hr, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END, Stage.FIRST,
                DeliveryMethod.ELECTRONIC, null)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 대상자_조건_밖_사원은_목록에서_빠지고_1차_촉구를_거부한다() {
        setting(true, true, java.util.Set.of(999L));
        AnnualLeavePromotionService svc = at(7, 5);
        assertThat(svc.targets(hr, false)).isEmpty();
        assertThatThrownBy(() -> svc.send(hr, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END, Stage.FIRST,
                DeliveryMethod.ELECTRONIC, null)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST));
        setting(true, true, java.util.Set.of(EMP));
        assertThat(svc.targets(hr, false)).hasSize(1);
    }

    @Test
    void 일년_미만_미적용이면_제61조_제2항_묶음은_목록에서_빠지고_이미_촉구한_묶음은_남는다() {
        when(rates.trackOf(any(), any(), any())).thenReturn(Optional.of(Track.UNDER_ONE_YEAR));
        when(rates.scheduleOf(eq(Track.UNDER_ONE_YEAR), any(), any())).thenAnswer(inv -> Optional.of(
                AnnualLeavePromotionRules.schedule(Track.UNDER_ONE_YEAR, inv.getArgument(2), STUB)));
        setting(true, false, null);
        AnnualLeavePromotionService svc = at(7, 5);
        assertThat(svc.targets(hr, false)).isEmpty();
        setting(true, true, null);
        assertThat(svc.targets(hr, false)).extracting(TargetView::track).containsExactly("UNDER_ONE_YEAR");
        setting(true, false, null);
        when(mapper.findFrom(eq(C), any())).thenReturn(List.of(new NoticeRow(7L, EMP, "UNDER_ONE_YEAR", USE_END,
                "FIRST", 3, 1, LocalDate.of(2099, 7, 1), LocalDate.of(2099, 7, 10), "1차", "ELECTRONIC",
                LocalDateTime.of(2099, 7, 2, 9, 0), "hr1", null, null, null, null)));
        assertThat(svc.targets(hr, false)).hasSize(1);
    }

    private static NoticeRow first(String method, LocalDateTime receivedAt, LocalDate replyDeadline,
            LocalDateTime planAt) {
        return new NoticeRow(7L, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST", 12, 1, LocalDate.of(2099, 7, 1),
                LocalDate.of(2099, 7, 10), "1차", method, LocalDateTime.of(2099, 7, 2, 9, 0), "hr1", receivedAt,
                receivedAt == null ? null : "hr1", replyDeadline, planAt);
    }

    @Test
    void 일차_촉구는_통지_가능_기간_안에_미사용_일수와_함께_남긴다() {
        AnnualLeavePromotionService svc = at(7, 5);
        ArgumentCaptor<NoticeRow> row = ArgumentCaptor.forClass(NoticeRow.class);
        when(mapper.findOne(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST"))
                .thenAnswer(inv -> Optional.of(first("ELECTRONIC", null, null, null)));

        NoticeView v = svc.send(hr, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END, Stage.FIRST,
                DeliveryMethod.ELECTRONIC, null));

        verify(mapper).insert(eq(C), row.capture());
        NoticeRow saved = row.getValue();
        assertThat(saved.stage()).isEqualTo("FIRST");
        assertThat(saved.unusedDaysNum()).isEqualTo(12);
        assertThat(saved.deadlineFrom()).isEqualTo(LocalDate.of(2099, 7, 1));
        assertThat(saved.deadlineTo()).isEqualTo(LocalDate.of(2099, 7, 10));
        assertThat(saved.noticeText()).contains("12일").contains("근로기준법 제61조").contains("2099-10-31");
        assertThat(saved.sentBy()).isEqualTo("hr1");
        assertThat(v.noticeId()).isEqualTo(7L);
        // 설정 양식이 없으면(null) 사용 중·기본 양식으로 통지문 PDF 를 만들고 통지에 연결한다
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Map<String, Object>> fields = ArgumentCaptor.forClass(java.util.Map.class);
        verify(documents).issueLeavePromoNotice(eq(C), eq(DocKind.LEAVE_PROMO_FIRST), org.mockito.ArgumentMatchers.isNull(),
                eq(EMP), fields.capture(), eq("hr1"));
        assertThat(fields.getValue()).containsEntry("promo.useEndDate", USE_END).containsEntry("promo.unusedDays", "12")
                .containsEntry("promo.replyDays", 10);
        verify(mapper).setDocIssue(C, 7L, 501L);
    }

    @Test
    void 통지문은_설정에서_고른_양식으로_만들고_양식을_못_쓰면_통지도_남기지_않는다() {
        LeavePromoSettingService.Setting s = new LeavePromoSettingService.Setting(LocalDate.of(2099, 1, 1), true, true,
                null, true, LeavePromoSettingService.SendMode.MANUAL,
                LeavePromoSettingService.SecondDateRule.MANUAL_ONLY, 7, 11L, 21L, "hr1", null);
        when(settings.current(eq(C), any())).thenReturn(s);
        when(settings.coverage(eq(C), eq(s), any())).thenReturn(new LeavePromoSettingService.Coverage(true, null));
        when(mapper.findOne(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST"))
                .thenAnswer(inv -> Optional.of(first("ELECTRONIC", null, null, null)));
        SendRequest req = new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END, Stage.FIRST, DeliveryMethod.ELECTRONIC,
                null);
        at(7, 5).send(hr, req);
        verify(documents).issueLeavePromoNotice(eq(C), eq(DocKind.LEAVE_PROMO_FIRST), eq(11L), eq(EMP), any(),
                eq("hr1"));

        when(documents.issueLeavePromoNotice(eq(C), any(), eq(11L), anyLong(), any(), any()))
                .thenThrow(new DocumentException(org.springframework.http.HttpStatus.CONFLICT, "양식을 쓸 수 없어요"));
        assertThatThrownBy(() -> at(7, 5).send(hr, req)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
    }

    @Test
    void 통지문_PDF는_본인이나_전체_조회_권한만_받고_보관본이_없으면_404() {
        NoticeRow n = first("ELECTRONIC", null, null, null);
        when(mapper.findNotice(C, 7L)).thenReturn(Optional.of(n));
        when(mapper.findDocIssue(C, 7L)).thenReturn(Optional.of(501L));
        DocumentService.Download d = new DocumentService.Download(ISSUE, new byte[] {1});
        when(documents.download(C, 501L)).thenReturn(d);
        assertThat(at(7, 5).noticePdf(self, 7L)).isSameAs(d);
        assertThat(at(7, 5).noticePdf(hr, 7L)).isSameAs(d);
        AuthUser other = TestAuthUsers.user("emp2", EMP + 100, Set.of("EMPLOYEE"), Set.of(), "127.0.0.1");
        assertThatThrownBy(() -> at(7, 5).noticePdf(other, 7L)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN));
        when(mapper.findDocIssue(C, 7L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> at(7, 5).noticePdf(hr, 7L)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND));
        when(mapper.findNotice(C, 8L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> at(7, 5).noticePdf(hr, 8L)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND));
    }

    @Test
    void 일차_촉구_기간_밖이면_보내지_않는다() {
        assertThatThrownBy(() -> at(6, 30).send(hr, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END,
                Stage.FIRST, DeliveryMethod.PAPER, null))).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("2099-07-01");
        assertThatThrownBy(() -> at(7, 11).send(hr, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END,
                Stage.FIRST, DeliveryMethod.PAPER, null))).isInstanceOf(AttendanceException.class);
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 일반_사원은_통지를_보낼_수_없다() {
        assertThatThrownBy(() -> at(7, 5).send(self, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END,
                Stage.FIRST, DeliveryMethod.PAPER, null))).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("권한");
    }

    @Test
    void 일차_기한이_지났는데_통지가_없으면_미통지자_목록에_나온다() {
        when(mapper.findFrom(C, LocalDate.of(2099, 7, 11))).thenReturn(List.of());
        List<TargetView> overdue = at(7, 11).targets(hr, true);
        assertThat(overdue).hasSize(1);
        assertThat(overdue.get(0).overdue()).isEqualTo(AnnualLeavePromotionService.FIRST_NOT_SENT);
        assertThat(overdue.get(0).unusedDays()).isEqualTo("12");

        when(mapper.findFrom(C, LocalDate.of(2099, 7, 10))).thenReturn(List.of());
        assertThat(at(7, 10).targets(hr, true)).isEmpty();
        assertThat(at(7, 10).targets(hr, false)).hasSize(1);
    }

    @Test
    void 회신_기한이_지나도_제출이_없고_이차_기한이_지나면_이차_미통보로_나온다() {
        when(mapper.findFrom(C, LocalDate.of(2099, 11, 1))).thenReturn(List.of(
                first("PAPER", LocalDateTime.of(2099, 7, 2, 0, 0), LocalDate.of(2099, 7, 12), null)));
        List<TargetView> overdue = at(11, 1).targets(hr, true);
        assertThat(overdue).singleElement().satisfies(t -> {
            assertThat(t.overdue()).isEqualTo(AnnualLeavePromotionService.SECOND_NOT_SENT);
            assertThat(t.secondRequired()).isTrue();
        });

        when(mapper.findFrom(C, LocalDate.of(2099, 11, 1))).thenReturn(List.of(first("PAPER",
                LocalDateTime.of(2099, 7, 2, 0, 0), LocalDate.of(2099, 7, 12), LocalDateTime.of(2099, 7, 5, 0, 0))));
        assertThat(at(11, 1).targets(hr, true)).isEmpty();
    }

    @Test
    void 미사용_연차가_없으면_이차_통보_필요나_기한_초과로_보지_않는다() {
        when(usage.ledgerPools(C, EMP)).thenReturn(List.of(new Pool("HIRE_DATE", "ANNUAL",
                LocalDate.of(2099, 1, 1), USE_END, LeaveDays.of(15), LeaveDays.of(15))));
        when(mapper.findFrom(C, LocalDate.of(2099, 11, 1))).thenReturn(List.of(
                first("PAPER", LocalDateTime.of(2099, 7, 2, 0, 0), LocalDate.of(2099, 7, 12), null)));

        assertThat(at(11, 1).targets(hr, true)).isEmpty();
        assertThat(at(11, 1).targets(hr, false)).singleElement().satisfies(t -> {
            assertThat(t.secondRequired()).isFalse();
            assertThat(t.overdue()).isNull();
        });
    }

    @Test
    void 서면_통지는_인사담당이_수령일을_기록하고_회신_기한은_받은_날_다음_날부터_센다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("PAPER", null, null, null)));
        when(mapper.markReceived(eq(C), eq(7L), any(), eq("hr1"), any())).thenReturn(1);
        when(mapper.findNotice(C, 7L)).thenReturn(Optional.of(first("PAPER", LocalDateTime.of(2099, 7, 3, 0, 0),
                LocalDate.of(2099, 7, 13), null)));

        at(7, 5).receive(hr, 7L, new ReceiptRequest(LocalDate.of(2099, 7, 3)));

        // 민법 제157조: 받은 날 불산입 → 7-3 수령, 10일(스텁) → 7-13 만료
        verify(mapper).markReceived(C, 7L, LocalDateTime.of(2099, 7, 3, 0, 0), "hr1", LocalDate.of(2099, 7, 13));
    }

    @Test
    void 서면_수령일은_필수이고_발송일_전이나_미래일_수_없다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("PAPER", null, null, null)));
        AnnualLeavePromotionService svc = at(7, 5);
        assertThatThrownBy(() -> svc.receive(hr, 7L, null)).isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> svc.receive(hr, 7L, new ReceiptRequest(LocalDate.of(2099, 7, 1))))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> svc.receive(hr, 7L, new ReceiptRequest(LocalDate.of(2099, 7, 6))))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 전자_통지는_본인만_수신_확인한다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC", null, null, null)));
        assertThatThrownBy(() -> at(7, 5).receive(hr, 7L, null)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("본인");

        when(mapper.markReceived(eq(C), eq(7L), any(), eq("emp1"), any())).thenReturn(1);
        when(mapper.findNotice(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC", null, null, null)));
        at(7, 5).receive(self, 7L, null);
        verify(mapper).markReceived(C, 7L, LocalDateTime.of(2099, 7, 5, 9, 0), "emp1", LocalDate.of(2099, 7, 15));
    }

    @Test
    void 사원은_회신_기한_안에_미사용_일수_이내로_사용_시기를_제출한다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC",
                LocalDateTime.of(2099, 7, 3, 9, 0), LocalDate.of(2099, 7, 13), null)));
        when(mapper.markPlanSubmitted(eq(C), eq(7L), any())).thenReturn(1);
        when(mapper.findNotice(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC", null, null, null)));

        at(7, 13).submitPlan(self, 7L, new PlanRequest(List.of(LocalDate.of(2099, 8, 2), LocalDate.of(2099, 8, 1),
                LocalDate.of(2099, 8, 3), LocalDate.of(2099, 8, 4), LocalDate.of(2099, 8, 5),
                LocalDate.of(2099, 8, 6), LocalDate.of(2099, 8, 7), LocalDate.of(2099, 8, 8),
                LocalDate.of(2099, 8, 9), LocalDate.of(2099, 8, 10), LocalDate.of(2099, 8, 11),
                LocalDate.of(2099, 8, 12))));

        verify(mapper).insertDate(C, 7L, LocalDate.of(2099, 8, 1));
        verify(mapper).insertDate(C, 7L, LocalDate.of(2099, 8, 2));
        assertThatThrownBy(() -> at(7, 14).submitPlan(self, 7L, new PlanRequest(List.of(LocalDate.of(2099, 8, 1)))))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("기한");
        assertThatThrownBy(() -> at(7, 13).submitPlan(hr, 7L, new PlanRequest(List.of(LocalDate.of(2099, 8, 1)))))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("본인");
    }

    @Test
    void 사원_회신은_통지_후_사용분을_뺀_현재_미사용_일수를_기준으로_검사한다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC",
                LocalDateTime.of(2099, 7, 3, 9, 0), LocalDate.of(2099, 7, 13), null)));
        when(usage.ledgerPools(C, EMP)).thenReturn(List.of(new Pool("HIRE_DATE", "ANNUAL",
                LocalDate.of(2099, 1, 1), USE_END, LeaveDays.of(15), LeaveDays.of(5))));
        when(mapper.markPlanSubmitted(eq(C), eq(7L), any())).thenReturn(1);
        when(mapper.findNotice(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC", null, null, null)));
        List<LocalDate> currentUnusedDates = LocalDate.of(2099, 8, 1)
                .datesUntil(LocalDate.of(2099, 8, 11)).toList();

        at(7, 13).submitPlan(self, 7L, new PlanRequest(currentUnusedDates));

        InOrder lockBeforeBalanceRead = inOrder(employees, usage);
        lockBeforeBalanceRead.verify(employees).findForUpdate(C, EMP);
        lockBeforeBalanceRead.verify(usage).ledgerPools(C, EMP);
        verify(mapper).markPlanSubmitted(eq(C), eq(7L), any());
        verify(mapper).insertDate(C, 7L, LocalDate.of(2099, 8, 10));
    }

    @Test
    void 기존_휴가와_겹치는_날짜는_미사용분의_사용_시기로_제출할_수_없다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC",
                LocalDateTime.of(2099, 7, 3, 9, 0), LocalDate.of(2099, 7, 13), null)));
        LeaveRequest existing = mock(LeaveRequest.class);
        when(existing.getRequestId()).thenReturn(11L);
        List<LocalDate> dates = LocalDate.of(2099, 8, 1).datesUntil(LocalDate.of(2099, 8, 13)).toList();
        when(leaveRequests.findOverlapping(eq(C), eq(List.of(EMP)), any(), eq(LocalDate.of(2099, 8, 1)),
                eq(LocalDate.of(2099, 8, 12)))).thenReturn(List.of(existing));
        when(leaveRequestDays.findDays(C, List.of(11L), LocalDate.of(2099, 8, 1), LocalDate.of(2099, 8, 12)))
                .thenReturn(List.of(new LeaveRequestDay(C, 11L, LocalDate.of(2099, 8, 1),
                        WorkHoursCalculator.LeaveKind.FULL_DAY, 480, 1, 1)));

        assertThatThrownBy(() -> at(7, 13).submitPlan(self, 7L, new PlanRequest(dates)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("결재 중이거나 승인된 휴가");
        verify(mapper, never()).markPlanSubmitted(any(), anyLong(), any());
    }

    @Test
    void 다른_촉진_묶음에서_정한_날짜는_사용_시기로_다시_제출할_수_없다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC",
                LocalDateTime.of(2099, 7, 3, 9, 0), LocalDate.of(2099, 7, 13), null)));
        List<LocalDate> dates = LocalDate.of(2099, 8, 1).datesUntil(LocalDate.of(2099, 8, 13)).toList();
        when(mapper.findPlannedDates(C, EMP, LocalDate.of(2099, 8, 1), LocalDate.of(2099, 8, 12)))
                .thenReturn(List.of(LocalDate.of(2099, 8, 2)));

        assertThatThrownBy(() -> at(7, 13).submitPlan(self, 7L, new PlanRequest(dates)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("다른 연차 사용촉진 계획");
        verify(mapper, never()).markPlanSubmitted(any(), anyLong(), any());
    }

    @Test
    void 사용_시기_날짜는_사용기간_안_중복_없이_미사용_일수_전부를_정한다() {
        LocalDate today = LocalDate.of(2099, 7, 5);
        LeaveDays half = new LeaveDays(3, 2);
        assertThat(AnnualLeavePromotionService.checkDates(List.of(LocalDate.of(2099, 8, 2), LocalDate.of(2099, 8, 1)),
                today, USE_END, half)).containsExactly(LocalDate.of(2099, 8, 1), LocalDate.of(2099, 8, 2));
        assertThatThrownBy(() -> AnnualLeavePromotionService.checkDates(List.of(LocalDate.of(2099, 8, 1),
                LocalDate.of(2099, 8, 2), LocalDate.of(2099, 8, 3)), today, USE_END, half))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> AnnualLeavePromotionService.checkDates(List.of(LocalDate.of(2099, 8, 1)), today,
                USE_END, half)).isInstanceOf(AttendanceException.class).hasMessageContaining("모두");
        assertThatThrownBy(() -> AnnualLeavePromotionService.checkDates(List.of(LocalDate.of(2100, 1, 1)), today,
                USE_END, half)).isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> AnnualLeavePromotionService.checkDates(List.of(LocalDate.of(2099, 7, 4)), today,
                USE_END, half)).isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> AnnualLeavePromotionService.checkDates(List.of(LocalDate.of(2099, 8, 1),
                LocalDate.of(2099, 8, 1)), today, USE_END, half)).isInstanceOf(AttendanceException.class);
    }

    @Test
    void 사용_시기는_근무유형이_배정된_소정근로일이어야_한다() {
        when(mapper.findByIdForUpdate(C, 7L)).thenReturn(Optional.of(first("ELECTRONIC",
                LocalDateTime.of(2099, 7, 3, 9, 0), LocalDate.of(2099, 7, 13), null)));
        when(workHours.scheduledDays(eq(C), eq(EMP), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            return from.datesUntil(to.plusDays(1)).map(d -> new ScheduledDay(d,
                    d.equals(LocalDate.of(2099, 8, 12)) ? DayKind.HOLIDAY : DayKind.WORKDAY, true, 480)).toList();
        });
        List<LocalDate> dates = LocalDate.of(2099, 8, 1).datesUntil(LocalDate.of(2099, 8, 13)).toList();

        assertThatThrownBy(() -> at(7, 13).submitPlan(self, 7L, new PlanRequest(dates)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("소정근로일");
        verify(mapper, never()).markPlanSubmitted(any(), anyLong(), any());
    }

    @Test
    void 이차_지정_통보는_회신_기한이_지나고_제출이_없을_때만_보낸다() {
        List<LocalDate> useDates = LocalDate.of(2099, 9, 1).datesUntil(LocalDate.of(2099, 9, 13)).toList();
        SendRequest req = new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END, Stage.SECOND, DeliveryMethod.PAPER,
                useDates);
        when(mapper.findOne(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST")).thenReturn(Optional.of(
                first("PAPER", LocalDateTime.of(2099, 7, 3, 0, 0), LocalDate.of(2099, 7, 13), null)));
        assertThatThrownBy(() -> at(7, 13).send(hr, req)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("2099-07-13");
        assertThatThrownBy(() -> at(11, 1).send(hr, req)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("2099-10-31");

        NoticeRow second = new NoticeRow(8L, EMP, "ONE_YEAR_OR_MORE", USE_END, "SECOND", 12, 1, null,
                LocalDate.of(2099, 10, 31), "2차", "PAPER", LocalDateTime.of(2099, 7, 14, 9, 0), "hr1", null, null,
                null, null);
        when(mapper.findOne(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "SECOND")).thenReturn(Optional.of(second));
        ArgumentCaptor<NoticeRow> row = ArgumentCaptor.forClass(NoticeRow.class);
        at(7, 14).send(hr, req);
        verify(mapper).insert(eq(C), row.capture());
        assertThat(row.getValue().deadlineFrom()).isNull();
        assertThat(row.getValue().deadlineTo()).isEqualTo(LocalDate.of(2099, 10, 31));
        assertThat(row.getValue().noticeText()).contains("2099-09-01");
        verify(mapper).insertDate(C, 8L, LocalDate.of(2099, 9, 1));
    }

    @Test
    void 사원이_사용_시기를_제출했으면_이차_통보를_보내지_않는다() {
        when(mapper.findOne(C, EMP, "ONE_YEAR_OR_MORE", USE_END, "FIRST")).thenReturn(Optional.of(first("PAPER",
                LocalDateTime.of(2099, 7, 3, 0, 0), LocalDate.of(2099, 7, 13), LocalDateTime.of(2099, 7, 5, 0, 0))));
        assertThatThrownBy(() -> at(7, 14).send(hr, new SendRequest(EMP, Track.ONE_YEAR_OR_MORE, USE_END,
                Stage.SECOND, DeliveryMethod.PAPER, List.of(LocalDate.of(2099, 9, 1)))))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("제출");
    }

    @Test
    void 다른_사원의_촉진_현황은_전체_조회_권한이_있어야_본다() {
        AuthUser other = TestAuthUsers.user("emp9", 9L, Set.of("EMPLOYEE"), Set.of(), "127.0.0.1");
        assertThatThrownBy(() -> at(7, 5).forEmployee(other, EMP)).isInstanceOf(AttendanceException.class);
        when(mapper.findByEmp(C, EMP)).thenReturn(List.of());
        assertThat(at(7, 5).forEmployee(self, EMP)).singleElement()
                .satisfies(t -> assertThat(t.firstNoticeTo()).isEqualTo(LocalDate.of(2099, 7, 10)));
    }
}
