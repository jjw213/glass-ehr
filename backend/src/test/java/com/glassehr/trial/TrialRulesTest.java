package com.glassehr.trial;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 무료체험(#178) 신청서 검사·만료 안내 시점·데모 출퇴근 날짜. DB 없이 돈다. */
class TrialRulesTest {

    private static TrialForm form(String email, String phone, String band, String pw, Boolean consent, String version) {
        return new TrialForm(" 예시상사 ", " 예시담당 ", email, phone, band, pw, consent, version).normalized();
    }

    private static TrialForm ok() {
        return form(" Trial@Example.COM ", "010-0000-0000", "30_99", "it-only-pass-1", true, TrialForm.CONSENT_VERSION);
    }

    @Test
    void 맞는_신청서는_통과하고_이메일은_소문자로_정리한다() {
        TrialForm f = ok();
        assertThatCode(f::validate).doesNotThrowAnyException();
        assertThat(f.email()).isEqualTo("trial@example.com");
        assertThat(f.companyName()).isEqualTo("예시상사");
    }

    @Test
    void 동의하지_않거나_동의_안내_판이_다르면_거부한다() {
        assertThatThrownBy(form("a@example.com", "0200000000", "30_99", "it-only-pass-1", false,
                TrialForm.CONSENT_VERSION)::validate).hasMessageContaining("동의");
        assertThatThrownBy(form("a@example.com", "0200000000", "30_99", "it-only-pass-1", null,
                TrialForm.CONSENT_VERSION)::validate).hasMessageContaining("동의");
        assertThatThrownBy(form("a@example.com", "0200000000", "30_99", "it-only-pass-1", true, "2000-01-01")::validate)
                .hasMessageContaining("동의");
    }

    @Test
    void 형식이_틀린_항목은_거부한다() {
        String v = TrialForm.CONSENT_VERSION;
        assertThatThrownBy(form("no-at-sign", "0200000000", "30_99", "it-only-pass-1", true, v)::validate)
                .hasMessageContaining("이메일");
        assertThatThrownBy(form("a@example.com", "02-12", "30_99", "it-only-pass-1", true, v)::validate)
                .hasMessageContaining("연락처");
        assertThatThrownBy(form("a@example.com", "010-0000-0000-0", "30_99", "it-only-pass-1", true, v)::validate)
                .hasMessageContaining("연락처");
        assertThatThrownBy(form("a@example.com", "0200000000", "1_4", "it-only-pass-1", true, v)::validate)
                .hasMessageContaining("구간");
        assertThatThrownBy(form("a@example.com", "0200000000", "5_29", "it-only-pass-1", true, v)::validate)
                .hasMessageContaining("구간");
        assertThatThrownBy(form("a@example.com", "0200000000", "30_99", "short", true, v)::validate)
                .hasMessageContaining("비밀번호");
        // BCrypt 72바이트 한도: 한글 25자(75바이트)는 거부, 24자(72바이트)는 통과
        assertThatThrownBy(form("a@example.com", "0200000000", "30_99", "가".repeat(25), true, v)::validate)
                .hasMessageContaining("비밀번호");
        assertThatCode(form("a@example.com", "0200000000", "30_99", "가".repeat(24), true, v)::validate)
                .doesNotThrowAnyException();
        assertThatThrownBy(new TrialForm(" ", "담당", "a@example.com", "0200000000", "30_99", "it-only-pass-1", true, v)
                .normalized()::validate).hasMessageContaining("회사 이름");
    }

    @Test
    void 구간마다_상시근로자_수_설정값은_구간_하한이다() {
        assertThat(TrialForm.BAND_HEADCOUNT).containsEntry("30_99", 30).doesNotContainKey("5_29")
                .containsEntry("100_299", 100).containsEntry("300_999", 300).containsEntry("1000_PLUS", 1000);
    }

    @Test
    void 만료_7일_전과_1일_전에_한_번씩_안내한다() {
        LocalDateTime ends = LocalDateTime.of(2026, 12, 16, 10, 0);
        // 7일 넘게 남음 → 없음
        assertThat(TrialLifecycleJob.noticeDue(ends.minusDays(8), ends, false, false))
                .isEqualTo(TrialLifecycleJob.Notice.NONE);
        // 정확히 7일 전(경계) → 7일 전 안내
        assertThat(TrialLifecycleJob.noticeDue(ends.minusDays(7), ends, false, false))
                .isEqualTo(TrialLifecycleJob.Notice.D7);
        // 이미 보냈으면 다시 안 보냄
        assertThat(TrialLifecycleJob.noticeDue(ends.minusDays(3), ends, true, false))
                .isEqualTo(TrialLifecycleJob.Notice.NONE);
        // 정확히 1일 전(경계) → 1일 전 안내(7일 전 안내를 못 보냈어도 1일 전 안내만)
        assertThat(TrialLifecycleJob.noticeDue(ends.minusDays(1), ends, false, false))
                .isEqualTo(TrialLifecycleJob.Notice.D1);
        assertThat(TrialLifecycleJob.noticeDue(ends.minusHours(2), ends, true, true))
                .isEqualTo(TrialLifecycleJob.Notice.NONE);
        // 종료 시각이 지나면 안내 대신 만료 처리
        assertThat(TrialLifecycleJob.noticeDue(ends, ends, false, false)).isEqualTo(TrialLifecycleJob.Notice.NONE);
    }

    @Test
    void 데모_출퇴근은_오늘을_빼고_최근_평일만_쓴다() {
        // 2026-12-07 은 월요일: 앞선 평일 5일은 11-30(월)~12-04(금)
        assertThat(TrialDemoData.recentWeekdays(LocalDate.of(2026, 12, 7), 5)).containsExactly(
                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2),
                LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 4));
    }

    @Test
    void 체험_코드는_신청_번호로_정하고_형식_제약에_맞는다() {
        assertThat(TrialService.slugOf(12)).isEqualTo("trial-12");
        assertThat(TrialService.tenantIdOf(12)).isEqualTo("TR12");
        assertThat(TrialService.enterCdOf(12)).isEqualTo("TE12");
        assertThat(TrialService.bizRegNoOf(12)).isEqualTo("9900000012").hasSize(10);
        assertThat(TrialService.tenantIdOf(99_999_999L)).hasSizeLessThanOrEqualTo(10);
    }
}
