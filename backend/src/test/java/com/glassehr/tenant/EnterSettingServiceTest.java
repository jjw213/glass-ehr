package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.PublicHolidayPaidRule;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.legalrate.LegalScopeMapper;
import com.glassehr.legalrate.LegalScopeRow;
import com.glassehr.tenant.EnterSettingService.SettingException;
import com.glassehr.tenant.EnterSettingService.SettingView;
import com.glassehr.tenant.EnterSettingService.UpdateRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 법인별 회사 설정(#131): 법인 값 우선·기본값 대체·적용시작일·입력 검증·변경 이력, 규모별 시행 판정 연결. */
class EnterSettingServiceTest {

    private static final String A = "C001";
    private static final String B = "ZZ02";
    private static final LocalDate D = LocalDate.of(2099, 1, 1);

    private final EnterSettingRepository repo = mock(EnterSettingRepository.class);
    // 서울 2099-06-01 09:00
    private final Clock clock = Clock.fixed(Instant.parse("2099-06-01T00:00:00Z"), ZoneId.of("UTC"));
    private final EnterSettingService service = new EnterSettingService(repo, defaults(), clock);

    private static Map<EnterSettingKey, Integer> defaults() {
        Map<EnterSettingKey, Integer> m = new EnumMap<>(EnterSettingKey.class);
        for (EnterSettingKey k : EnterSettingKey.values()) {
            if (k.property != null) { // 기본값을 두지 않는 키(상시근로자 수·월 기준시간)는 넣지 않는다
                m.put(k, 30);
            }
        }
        // 0/1 설정(#142 취소 발령 사유 필수)은 0~1 범위 기본값
        m.put(EnterSettingKey.APPOINTMENT_CANCEL_REASON_REQUIRED, 1);
        // 2026-12-26 퇴직 발령일 기준(0=발령일이 퇴직일, 1=발령일부터 퇴직)
        m.put(EnterSettingKey.HR_RETIRE_APPT_DATE_MODE, 0);
        // #161 연장근로 보상 방식(0=가산수당)·사원 선택(0=불가)도 0~1 범위
        m.put(EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, 0);
        m.put(EnterSettingKey.OVERTIME_COMP_EMP_CHOICE, 0);
        // #355 주 시작 요일(1~7, 기본 월요일)·변경 주 처리(0~1)
        m.put(EnterSettingKey.WEEK_START_DAY, 1);
        // #417 급여 일할 방식(1=달력 일수만)
        m.put(EnterSettingKey.PAY_PRORATION_METHOD, 1);
        m.put(EnterSettingKey.WEEK_START_TRANSITION, 0);
        // #372 연장근로 신청 시점·기록 없는 날·사후 결재선(0/1), 사후 신청 기한(0~31)
        m.put(EnterSettingKey.OVERTIME_REQUEST_TIMING, 0);
        m.put(EnterSettingKey.OVERTIME_POST_NO_RECORD, 0);
        m.put(EnterSettingKey.OVERTIME_POST_APPROVAL_LINE, 0);
        m.put(EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7);
        // #356 외부 근태 가져오기 겹침 처리(0~2)
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT, 0);
        // #357 외부 근태 가져오기 2(0~2, 0~1)
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_OVERTIME_APPROVAL, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_DEEMED, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_DEDUCT, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_SHORTAGE, 0);
        // #371 문서 로고·직인 표시·셀프 발급 직인 포함도 0~1 범위
        for (EnterSettingKey k : EnterSettingKey.values()) {
            if (k.name().startsWith("DOC_LOGO_") || k.name().startsWith("DOC_SEAL_")) {
                m.put(k, 1);
            }
        }
        // #390 화면 디자인(장면 0~2, 야간·개인 변경 허용 0~1)
        m.put(EnterSettingKey.DESIGN_SCENE, 0);
        m.put(EnterSettingKey.DESIGN_NIGHT, 0);
        m.put(EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 1);
        // #391 개인 사진 허용 0~1
        m.put(EnterSettingKey.DESIGN_PHOTO_ALLOWED, 1);
        // #392 테마(강조색 RGB 정수 #ff7a2f, 유리 보통, 글자 보통)
        m.put(EnterSettingKey.DESIGN_ACCENT, 0xff7a2f);
        m.put(EnterSettingKey.DESIGN_GLASS, 1);
        m.put(EnterSettingKey.DESIGN_FONT_SIZE, 0);
        // #445 입사·퇴직 계정 처리(모두 0~1)
        m.put(EnterSettingKey.HR_ACCOUNT_AUTO_CREATE, 1);
        m.put(EnterSettingKey.HR_ACCOUNT_LOGIN_ID_RULE, 0);
        m.put(EnterSettingKey.HR_ACCOUNT_RETIRE_ACTION, 0);
        // #448 타각 위치 지도 표시 0~1
        m.put(EnterSettingKey.ATTENDANCE_PUNCH_MAP, 0);
        return m;
    }

    @Test
    void 법인_값이_없으면_기본값_있으면_그_법인_값() {
        when(repo.findEffective(A, "CONTRACT_EXPIRY_ALERT_DAYS", D)).thenReturn(Optional.of(12));
        when(repo.findEffective(B, "CONTRACT_EXPIRY_ALERT_DAYS", D)).thenReturn(Optional.empty());
        assertThat(service.value(A, EnterSettingKey.CONTRACT_EXPIRY_ALERT_DAYS, D)).isEqualTo(12);
        assertThat(service.value(B, EnterSettingKey.CONTRACT_EXPIRY_ALERT_DAYS, D)).isEqualTo(30);
    }

    /** #171: 상시근로자 수는 서버 기본값이 없다. 법인 값이 없는 날짜면 예외(409)이고 기본값으로 판정하지 않는다. */
    @Test
    void 상시근로자_수는_법인_값이_없으면_예외() {
        when(repo.findEffective(A, "WORKPLACE_REGULAR_HEADCOUNT", D)).thenReturn(Optional.of(12));
        when(repo.findEffective(B, "WORKPLACE_REGULAR_HEADCOUNT", D)).thenReturn(Optional.empty());
        assertThat(service.value(A, EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT, D)).isEqualTo(12);
        assertThatThrownBy(() -> service.value(B, EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT, D))
                .isInstanceOfSatisfying(EnterSettingMissingException.class, e -> {
                    assertThat(e.key()).isEqualTo(EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT);
                    assertThat(e.date()).isEqualTo(D);
                    assertThat(e.getMessage()).contains("상시근로자 수");
                });
    }

    @Test
    void 기본값이_범위_밖이거나_기본값을_두지_않는_키에_주면_시작하지_않는다() {
        Map<EnterSettingKey, Integer> m = defaults();
        m.put(EnterSettingKey.CONTRACT_EXPIRY_ALERT_DAYS, -1);
        assertThatThrownBy(() -> new EnterSettingService(repo, m, clock)).isInstanceOf(IllegalArgumentException.class);
        Map<EnterSettingKey, Integer> withHeadcount = defaults();
        withHeadcount.put(EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT, 30);
        assertThatThrownBy(() -> new EnterSettingService(repo, withHeadcount, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 목록은_오늘_적용값과_앞으로_적용될_값을_함께_보여준다() {
        LocalDateTime t = LocalDateTime.of(2099, 1, 1, 9, 0);
        when(repo.findByEnterCd(A)).thenReturn(List.of(
                new EnterSettingRepository.Entry("WORKPLACE_REGULAR_HEADCOUNT", LocalDate.of(2099, 1, 1), 20, "hr", t),
                new EnterSettingRepository.Entry("WORKPLACE_REGULAR_HEADCOUNT", LocalDate.of(2099, 6, 1), 40, "hr", t),
                new EnterSettingRepository.Entry("WORKPLACE_REGULAR_HEADCOUNT", LocalDate.of(2099, 7, 1), 50, "hr", t)));
        List<SettingView> views = service.list(A);
        assertThat(views).extracting(SettingView::key)
                .containsExactly(java.util.Arrays.stream(EnterSettingKey.values()).map(Enum::name).toArray(String[]::new));
        SettingView hc = views.get(0);
        // 오늘(서울 2099-06-01)이 적용시작일인 값이 오늘 값.
        assertThat(hc.value()).isEqualTo(40);
        assertThat(hc.effectiveFrom()).isEqualTo(LocalDate.of(2099, 6, 1));
        assertThat(hc.entries()).hasSize(3);
        assertThat(hc.defaultValue()).as("상시근로자 수는 기본값 없음(#171)").isNull();
        SettingView other = views.get(1);
        assertThat(other.value()).isEqualTo(30);
        assertThat(other.effectiveFrom()).isNull();
        // 등록된 값이 없는 법인: 상시근로자 수는 미등록(null)으로 보인다.
        SettingView none = service.list(B).get(0);
        assertThat(none.value()).isNull();
        assertThat(none.defaultValue()).isNull();
    }

    @Test
    void 새로_등록하면_값과_이력을_남기고_바꾸면_옛_값을_이력에_남긴다() {
        when(repo.lockValue(A, "CONTRACT_EXPIRY_ALERT_DAYS", D)).thenReturn(Optional.empty());
        service.update(A, "CONTRACT_EXPIRY_ALERT_DAYS", new UpdateRequest(D, new BigDecimal("45")), "hr1");
        verify(repo).insert(eq(A), eq("CONTRACT_EXPIRY_ALERT_DAYS"), eq(D), eq(45), eq("hr1"), any());
        verify(repo).insertChange(eq(A), eq("CONTRACT_EXPIRY_ALERT_DAYS"), eq(D), eq(null), eq(45), eq("hr1"), any());

        when(repo.lockValue(A, "AGREEMENT_EXPIRY_ALERT_DAYS", D)).thenReturn(Optional.of(30));
        service.update(A, "AGREEMENT_EXPIRY_ALERT_DAYS", new UpdateRequest(D, new BigDecimal("14")), "hr1");
        verify(repo).update(eq(A), eq("AGREEMENT_EXPIRY_ALERT_DAYS"), eq(D), eq(14), eq("hr1"), any());
        verify(repo).insertChange(eq(A), eq("AGREEMENT_EXPIRY_ALERT_DAYS"), eq(D), eq(30), eq(14), eq("hr1"), any());
    }

    @Test
    void 같은_값이면_이력을_남기지_않는다() {
        when(repo.lockValue(A, "CONTRACT_EXPIRY_ALERT_DAYS", D)).thenReturn(Optional.of(30));
        service.update(A, "CONTRACT_EXPIRY_ALERT_DAYS", new UpdateRequest(D, new BigDecimal("30.0")), "hr1");
        verify(repo, never()).update(anyString(), anyString(), any(), anyInt(), anyString(), any());
        verify(repo, never()).insertChange(anyString(), anyString(), any(), any(), anyInt(), anyString(), any());
    }

    @Test
    void 잘못된_입력은_400_없는_키는_404() {
        for (UpdateRequest bad : List.of(new UpdateRequest(null, BigDecimal.TEN), new UpdateRequest(D, null),
                new UpdateRequest(D, new BigDecimal("1.5")), new UpdateRequest(D, BigDecimal.ZERO),
                new UpdateRequest(D, new BigDecimal("1000001")))) {
            assertThatThrownBy(() -> service.update(A, "WORKPLACE_REGULAR_HEADCOUNT", bad, "hr1"))
                    .isInstanceOfSatisfying(SettingException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> service.update(A, "NO_SUCH", new UpdateRequest(D, BigDecimal.TEN), "hr1"))
                .isInstanceOfSatisfying(SettingException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(repo, never()).insert(anyString(), anyString(), any(), anyInt(), anyString(), any());
    }

    /** #172: 첨부 크기는 서버 상한(기본값 30MB) 이하만 받고, 화면 최대값도 서버 상한이다. 묶음은 '운영 설정'. */
    @Test
    void 첨부_크기_법인_값은_서버_상한_이하만() {
        assertThatThrownBy(() -> service.update(A, "AGREEMENT_MAX_FILE_MB", new UpdateRequest(D, BigDecimal.valueOf(31)),
                "hr1")).isInstanceOfSatisfying(SettingException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("1~30MB");
                });
        service.update(A, "AGREEMENT_MAX_FILE_MB", new UpdateRequest(D, BigDecimal.valueOf(30)), "hr1");
        verify(repo).insert(eq(A), eq("AGREEMENT_MAX_FILE_MB"), eq(D), eq(30), eq("hr1"), any());
        SettingView v = service.list(A).stream().filter(s -> s.key().equals("AGREEMENT_MAX_FILE_MB")).findFirst()
                .orElseThrow();
        assertThat(v.max()).isEqualTo(30);
        assertThat(v.group()).isEqualTo("운영 설정");
        assertThat(service.list(A).get(0).group()).isEqualTo("규모");
    }

    /** #172: 범위를 벗어난 경고 기준·알림 일수는 거부한다. */
    @Test
    void 운영_설정_범위_밖은_거부() {
        for (String key : List.of("WEEKLY_HOURS_WARN_REMAIN_MINUTES", "CONTRACT_EXPIRY_ALERT_DAYS",
                "AGREEMENT_EXPIRY_ALERT_DAYS", "CONTRACT_FIXED_TERM_LIMIT_ALERT_DAYS")) {
            assertThatThrownBy(() -> service.update(A, key, new UpdateRequest(D, BigDecimal.valueOf(-1)), "hr1"))
                    .isInstanceOf(SettingException.class);
            assertThatThrownBy(() -> service.update(A, key, new UpdateRequest(D, BigDecimal.valueOf(10_081)), "hr1"))
                    .isInstanceOf(SettingException.class);
        }
        verify(repo, never()).insert(anyString(), anyString(), any(), anyInt(), anyString(), any());
    }

    /**
     * 근로기준법 제55조 제2항·부칙(규모별 시행일): legal_scope PUBLIC_HOLIDAY_PAID 적용 최소 상시근로자 수와
     * 그 법인의 그 날짜 상시근로자 수를 비교한다(#171). 하한 값은 임의의 가짜 값(법정 수치가 아님).
     */
    @Test
    void 공휴일_유급_규모별_시행_판정은_법인_설정의_상시근로자_수를_쓴다() {
        LegalScopeRow row = new LegalScopeRow(LegalScopeKey.PUBLIC_HOLIDAY_PAID.name(), D, null, 25, "시험법", "시험 부칙",
                "시험 근거", "https://example.invalid/test");
        LegalScopeMapper mapper = mock(LegalScopeMapper.class);
        when(mapper.findFirstEffectiveFrom(LegalScopeKey.PUBLIC_HOLIDAY_PAID.name())).thenReturn(D);
        when(mapper.findEffective(eq(LegalScopeKey.PUBLIC_HOLIDAY_PAID.name()), any())).thenReturn(List.of(row));
        LocalDate before = LocalDate.of(2099, 2, 28);
        LocalDate after = LocalDate.of(2099, 3, 1);
        // 법인 A: 3월 1일부터 상시근로자 수 25명(그 전 10명). 법인 B: 값 없음.
        when(repo.findEffective(A, "WORKPLACE_REGULAR_HEADCOUNT", before)).thenReturn(Optional.of(10));
        when(repo.findEffective(A, "WORKPLACE_REGULAR_HEADCOUNT", after)).thenReturn(Optional.of(25));
        when(repo.findEffective(eq(B), eq("WORKPLACE_REGULAR_HEADCOUNT"), any())).thenReturn(Optional.empty());
        PublicHolidayPaidRule rule = new PublicHolidayPaidRule(new LegalScope(mapper, service));

        assertThat(rule.appliesOn(A, before)).isFalse();
        assertThat(rule.appliesOn(A, after)).isTrue();
        // 값 없는 법인은 기본값으로 판정하지 않는다(#171, 409).
        assertThatThrownBy(() -> rule.appliesOn(B, before)).isInstanceOf(EnterSettingMissingException.class);

        // 같은 날짜라도 법인마다 판정이 다르다.
        when(repo.findEffective(B, "WORKPLACE_REGULAR_HEADCOUNT", before)).thenReturn(Optional.of(24));
        assertThat(rule.appliesOn(B, before)).isFalse();
        when(repo.findEffective(B, "WORKPLACE_REGULAR_HEADCOUNT", after)).thenReturn(Optional.of(30));
        assertThat(rule.appliesOn(B, after)).isTrue();
        // 첫 시행일 전이면 규모와 관계없이 적용하지 않는다.
        assertThat(rule.appliesOn(A, D.minusDays(1))).isFalse();
    }
}
