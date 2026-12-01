package com.glassehr.legalrate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 규모별 적용 판정 계약(상시근로자 수 경계·시행일 전후·0건/다건) 단위 테스트. DB 없이 돈다.
 * 하한·날짜는 경계 동작 설명용 가짜 값이며 실제 법령의 적용 규모·시행일이 아니다(실제 값은 legal_scope 시드).
 */
class LegalScopeTest {

    private static final String ENTER = "E1";

    /** SQL 필터 없이 같은 키의 모든 행을 돌려준다. 기간 판정은 서비스가 한다. */
    private static final class AllRowsMapper implements LegalScopeMapper {
        final List<LegalScopeRow> rows = new ArrayList<>();

        @Override
        public List<LegalScopeRow> findEffective(String scopeKey, LocalDate asOfDate) {
            return rows.stream().filter(r -> r.scopeKey().equals(scopeKey)).toList();
        }

        @Override
        public LocalDate findFirstEffectiveFrom(String scopeKey) {
            return rows.stream().filter(r -> r.scopeKey().equals(scopeKey)).map(LegalScopeRow::effectiveFrom)
                    .min(LocalDate::compareTo).orElse(null);
        }
    }

    private AllRowsMapper mapper;
    private EnterSettingService settings;
    private LegalScope scope;

    @BeforeEach
    void setUp() {
        mapper = new AllRowsMapper();
        settings = mock(EnterSettingService.class);
        scope = new LegalScope(mapper, settings);
        // 가짜 기준: 2026-01-01~2026-06-30 은 하한 30명, 2026-07-01 부터 하한 5명.
        mapper.rows.add(row(LegalScopeKey.ANNUAL_LEAVE, "2026-01-01", "2026-07-01", 30));
        mapper.rows.add(row(LegalScopeKey.ANNUAL_LEAVE, "2026-07-01", null, 5));
    }

    private static LegalScopeRow row(LegalScopeKey key, String from, String to, int min) {
        return new LegalScopeRow(key.name(), LocalDate.parse(from), to == null ? null : LocalDate.parse(to), min,
                "테스트법", "제1조", "테스트용 근거", "https://example.invalid/test");
    }

    private void headcount(int n) {
        when(settings.value(eq(ENTER), eq(EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT), any())).thenReturn(n);
    }

    private boolean applies(String date) {
        return scope.applies(LegalScopeKey.ANNUAL_LEAVE, ENTER, LocalDate.parse(date));
    }

    @Test
    void 하한_5명_기간에_4명은_미적용_5명은_적용() {
        headcount(4);
        assertThat(applies("2026-08-01")).isFalse();
        headcount(5);
        assertThat(applies("2026-08-01")).isTrue();
    }

    @Test
    void 하한_30명_기간에_29명은_미적용_30명은_적용() {
        headcount(29);
        assertThat(applies("2026-03-01")).isFalse();
        headcount(30);
        assertThat(applies("2026-03-01")).isTrue();
    }

    @Test
    void 하한이_바뀌는_시행일_전날과_당일() {
        headcount(29);
        assertThat(applies("2026-06-30")).isFalse();
        assertThat(applies("2026-07-01")).isTrue();
    }

    @Test
    void 법인_설정은_조회일_기준으로_읽는다() {
        when(settings.value(ENTER, EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT, LocalDate.parse("2026-03-01")))
                .thenReturn(30);
        when(settings.value(ENTER, EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT, LocalDate.parse("2026-03-02")))
                .thenReturn(29);
        assertThat(applies("2026-03-01")).isTrue();
        assertThat(applies("2026-03-02")).isFalse();
    }

    @Test
    void 첫_시행일_전날은_미적용_당일은_적용() {
        // legal-scope.csv 정답: 각 키 첫 시행일 전날은 N(예: PUBLIC_HOLIDAY_PAID 2019-12-31 300명).
        headcount(100);
        assertThat(applies("2025-12-31")).isFalse();
        assertThat(applies("2026-01-01")).isTrue();
    }

    @Test
    void 기준_사이에_빈_기간이_있으면_거부한다() {
        headcount(100);
        mapper.rows.clear();
        mapper.rows.add(row(LegalScopeKey.ANNUAL_LEAVE, "2026-01-01", "2026-03-01", 30));
        mapper.rows.add(row(LegalScopeKey.ANNUAL_LEAVE, "2026-04-01", null, 5));
        assertThatThrownBy(() -> applies("2026-03-15"))
                .isInstanceOf(LegalScopeException.class)
                .satisfies(e -> assertThat(((LegalScopeException) e).reason())
                        .isEqualTo(LegalScopeException.Reason.NOT_FOUND));
    }

    @Test
    void 시드가_없는_키는_기본값으로_판정하지_않는다() {
        headcount(100);
        assertThatThrownBy(() -> scope.applies(LegalScopeKey.RECRUITMENT_PROCEDURE, ENTER, LocalDate.parse("2026-08-01")))
                .isInstanceOf(LegalScopeException.class)
                .satisfies(e -> assertThat(((LegalScopeException) e).reason())
                        .isEqualTo(LegalScopeException.Reason.NOT_FOUND));
    }

    @Test
    void 기간이_겹치면_거부한다() {
        headcount(100);
        mapper.rows.add(row(LegalScopeKey.ANNUAL_LEAVE, "2026-08-01", null, 10));
        assertThatThrownBy(() -> applies("2026-08-01"))
                .isInstanceOf(LegalScopeException.class)
                .satisfies(e -> assertThat(((LegalScopeException) e).reason())
                        .isEqualTo(LegalScopeException.Reason.OVERLAPPING));
    }

    @Test
    void 조회_결과의_근거_조문을_돌려준다() {
        LegalScopeRow r = scope.effective(LegalScopeKey.ANNUAL_LEAVE, LocalDate.parse("2026-07-01"));
        assertThat(r.minHeadcount()).isEqualTo(5);
        assertThat(r.lawName()).isEqualTo("테스트법");
        assertThat(r.lawArticle()).isEqualTo("제1조");
    }
}
