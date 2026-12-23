package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.LeavePromoSettingRepository.Row;
import com.glassehr.attendance.LeavePromoSettingService.Coverage;
import com.glassehr.attendance.LeavePromoSettingService.SaveRequest;
import com.glassehr.attendance.LeavePromoSettingService.Setting;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.TestAuthUsers;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentDtos.TemplateView;
import com.glassehr.document.DocumentService;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 연차 사용 촉진 설정(#303): 적용시작일 이력·변경 기록·권한·적용 범위. 날짜는 가짜 값(2099년). */
class LeavePromoSettingServiceTest {

    private static final String C = "C001";
    private static final LocalDate TODAY = LocalDate.of(2099, 3, 10);

    private final LeavePromoSettingRepository repo = mock(LeavePromoSettingRepository.class);
    private final TargetEvaluator targets = mock(TargetEvaluator.class);
    private final DocumentService documents = mock(DocumentService.class);
    private final LeavePromoSettingService svc = new LeavePromoSettingService(repo, targets, documents,
            Clock.fixed(TODAY.atTime(9, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant(), ZoneId.of("Asia/Seoul")));
    private final AuthUser hr = TestAuthUsers.user("hr1", TestAuthUsers.HR_EMP, Set.of("HR", "EMPLOYEE"), Set.of(),
            "127.0.0.1");
    private final AuthUser emp = TestAuthUsers.user("emp1", TestAuthUsers.EMP_EMP, Set.of("EMPLOYEE"), Set.of(),
            "127.0.0.1");

    private static Row row(LocalDate from, boolean enabled) {
        return new Row(from, enabled, true, null, true, "MANUAL", "MANUAL_ONLY", 7, null, null, "hr1",
                LocalDateTime.of(2099, 1, 1, 9, 0));
    }

    private static SaveRequest req(LocalDate from, boolean enabled, boolean underOneYear) {
        return new SaveRequest(from, enabled, underOneYear, null, true, LeavePromoSettingService.SendMode.MANUAL,
                LeavePromoSettingService.SecondDateRule.MANUAL_ONLY, 7, null, null);
    }

    private static SaveRequest tpl(LocalDate from, Long first, Long second) {
        return new SaveRequest(from, true, true, null, true, LeavePromoSettingService.SendMode.MANUAL,
                LeavePromoSettingService.SecondDateRule.MANUAL_ONLY, 7, first, second);
    }

    private static TemplateView template(long id, DocKind kind, boolean use) {
        return new TemplateView(id, kind.name(), kind.label(), "양식" + id, use, LocalDateTime.of(2099, 1, 1, 9, 0));
    }

    @Test
    void 통지문_양식은_같은_법인의_같은_종류_사용_중_양식만_고르고_변경_기록에_남긴다() {
        when(documents.templatesOf(C, DocKind.LEAVE_PROMO_FIRST)).thenReturn(List.of(
                template(11L, DocKind.LEAVE_PROMO_FIRST, true), template(12L, DocKind.LEAVE_PROMO_FIRST, false)));
        when(documents.templatesOf(C, DocKind.LEAVE_PROMO_SECOND)).thenReturn(List.of(
                template(21L, DocKind.LEAVE_PROMO_SECOND, true)));
        // 사용 안 함 양식·다른 종류 양식·다른 법인 양식(목록에 없음)은 400
        for (SaveRequest bad : List.of(tpl(TODAY, 12L, null), tpl(TODAY, 21L, null), tpl(TODAY, null, 11L),
                tpl(TODAY, 999L, null))) {
            assertThatThrownBy(() -> svc.save(hr, bad)).isInstanceOfSatisfying(AttendanceException.class,
                    e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(repo, never()).insert(any(), any());

        when(repo.lock(C, TODAY)).thenReturn(Optional.of(row(TODAY, true)));
        Setting s = svc.save(hr, tpl(TODAY, 11L, 21L));
        assertThat(s.firstTemplateId()).isEqualTo(11L);
        assertThat(s.secondTemplateId()).isEqualTo(21L);
        verify(repo).insertChange(eq(C), eq(TODAY), anyString(),
                org.mockito.ArgumentMatchers.contains("\"firstTemplateId\":11"), eq("hr1"), any());
    }

    @Test
    void 발송_방식만_바꿔도_변경_기록을_남긴다() {
        when(repo.lock(C, TODAY)).thenReturn(Optional.of(row(TODAY, true)));
        Setting s = svc.save(hr, new SaveRequest(TODAY, true, true, null, true, LeavePromoSettingService.SendMode.AUTO,
                LeavePromoSettingService.SecondDateRule.EVEN_DRAFT, 3, null, null));
        assertThat(s.sendMode()).isEqualTo(LeavePromoSettingService.SendMode.AUTO);
        assertThat(s.remindDays()).isEqualTo(3);
        verify(repo).update(eq(C), any());
        verify(repo).insertChange(eq(C), eq(TODAY), anyString(),
                org.mockito.ArgumentMatchers.contains("\"sendMode\":\"AUTO\""), eq("hr1"), any());
    }

    @Test
    void 행이_없으면_기본값이고_적용시작일이_지난_가장_늦은_행을_쓴다() {
        when(repo.findEffective(C, TODAY)).thenReturn(Optional.empty());
        assertThat(svc.current(C, TODAY)).isEqualTo(Setting.DEFAULT);
        when(repo.findEffective(C, TODAY)).thenReturn(Optional.of(row(LocalDate.of(2099, 3, 1), false)));
        Setting s = svc.current(C, TODAY);
        assertThat(s.enabled()).isFalse();
        assertThat(s.effectiveFrom()).isEqualTo(LocalDate.of(2099, 3, 1));
    }

    @Test
    void 새_적용시작일은_새_행과_변경_기록을_남긴다() {
        when(repo.lock(C, TODAY.plusDays(1))).thenReturn(Optional.empty());
        Setting saved = svc.save(hr, req(TODAY.plusDays(1), false, false));
        assertThat(saved.enabled()).isFalse();
        verify(repo).insert(eq(C), any());
        verify(repo).insertChange(eq(C), eq(TODAY.plusDays(1)), isNull(), anyString(), eq("hr1"), any());
    }

    @Test
    void 같은_적용시작일은_고치고_값이_같으면_기록하지_않는다() {
        when(repo.lock(C, TODAY)).thenReturn(Optional.of(row(TODAY, true)));
        svc.save(hr, req(TODAY, true, true));
        verify(repo, never()).update(any(), any());
        verify(repo, never()).insertChange(any(), any(), any(), any(), any(), any());

        svc.save(hr, req(TODAY, false, true));
        verify(repo).update(eq(C), any());
        verify(repo).insertChange(eq(C), eq(TODAY), anyString(), anyString(), eq("hr1"), any());
    }

    @Test
    void 지난_적용시작일은_바꾸지_않고_일반_사원은_403() {
        assertThatThrownBy(() -> svc.save(hr, req(TODAY.minusDays(1), true, true)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> svc.save(emp, req(TODAY, true, true)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> svc.view(emp)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(repo, never()).insert(any(), any());
    }

    @Test
    void 적용_범위는_대상자_조건과_1년_미만_적용_여부를_따른다() {
        TargetRule rule = new TargetRule(TargetRule.VERSION, List.of(), List.of(5L), List.of());
        when(targets.targets(C, rule, TODAY)).thenReturn(List.of(5L));
        Coverage c = svc.coverage(C, new Setting(TODAY, true, false, rule, true,
                LeavePromoSettingService.SendMode.MANUAL, LeavePromoSettingService.SecondDateRule.MANUAL_ONLY, 7, null,
                null, null, null), TODAY);
        assertThat(c.covers(5L, Track.ONE_YEAR_OR_MORE)).isTrue();
        assertThat(c.covers(6L, Track.ONE_YEAR_OR_MORE)).isFalse();
        assertThat(c.covers(5L, Track.UNDER_ONE_YEAR)).isFalse();
        assertThat(c.covers(5L, Track.UNDER_ONE_YEAR_LATE)).isFalse();
        Coverage all = svc.coverage(C, Setting.DEFAULT, TODAY);
        assertThat(all.covers(6L, Track.UNDER_ONE_YEAR)).isTrue();
    }
}
