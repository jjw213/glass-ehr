package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.legalrate.LegalRateMapper;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 연차 사용 촉진 통지 기한(근로기준법 제61조)을 사람이 승인한 정답 tests/legal-fixtures/annual-leave-use-promotion.csv 와 대조한다.
 * 기준값은 시드 seed/legal_rate_annual_leave_promotion.sql(법령 데이터 PR #276)을 그대로 읽는다.
 */
class AnnualLeavePromotionFixtureTest {

    private static final String CSV = "tests/legal-fixtures/annual-leave-use-promotion.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_annual_leave_promotion.sql";
    private static final Pattern SEED_ROW = Pattern.compile(
            "insert_period\\(\\s*'([A-Z0-9_]+)',\\s*DATE '(\\d{4}-\\d{2}-\\d{2})',\\s*(NULL|DATE '\\d{4}-\\d{2}-\\d{2}'),"
                    + "\\s*([\\d.]+),\\s*'([A-Z]+)'");

    static AnnualLeavePromotionLegalRates seededRates() throws IOException {
        String sql = Files.readString(AnnualLeaveFixtures.repoFile(SEED), StandardCharsets.UTF_8);
        Matcher m = SEED_ROW.matcher(sql);
        List<LegalRateRow> rows = new ArrayList<>();
        while (m.find()) {
            LocalDate to = m.group(3).equals("NULL") ? null : LocalDate.parse(m.group(3).substring(6, 16));
            rows.add(new LegalRateRow(m.group(1), LocalDate.parse(m.group(2)), to, new BigDecimal(m.group(4)),
                    m.group(5), "seed", null));
        }
        assertThat(rows).hasSize(9);
        LegalRateMapper mapper = mock(LegalRateMapper.class);
        when(mapper.findEffective(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            return rows.stream().filter(r -> r.itemCode().equals(code) && r.isEffectiveOn(asOf)).toList();
        });
        when(mapper.findFirstEffectiveFrom(anyString())).thenAnswer(inv -> rows.stream()
                .filter(r -> r.itemCode().equals(inv.getArgument(0)))
                .map(LegalRateRow::effectiveFrom).min(Comparator.naturalOrder()).orElse(null));
        return new AnnualLeavePromotionLegalRates(new LegalRateService(mapper));
    }

    static Stream<Arguments> rows() throws IOException {
        List<List<String>> all = AnnualLeaveFixtures.readCsv(CSV);
        assertThat(all.get(0)).startsWith("사례", "근로자구분", "입사일", "연차발생일", "연차사용기간종료일(소멸일 전날)",
                "발생일수", "기대1차통지시작일", "기대1차통지마감일", "통지일", "기대사용시기제출마감일", "기대2차통지마감일");
        return all.subList(1, all.size()).stream().map(r -> Arguments.of(r.get(0), r));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void 통지_기한이_정답과_같다(String name, List<String> row) throws IOException {
        AnnualLeavePromotionRules.WorkerType type = AnnualLeavePromotionRules.WorkerType.valueOf(row.get(1));
        String[] grants = row.get(3).split("~");
        LocalDate firstGrant = LocalDate.parse(grants[0]);
        LocalDate lastGrant = LocalDate.parse(grants[grants.length - 1]);
        LocalDate useEnd = LocalDate.parse(row.get(4));

        Optional<AnnualLeavePromotionRules.Schedule> s = seededRates().schedule(type, firstGrant, lastGrant, useEnd);

        if (row.get(6).isEmpty()) {
            // 법률 제17185호 부칙 제2조: 시행일 전 발생한 1년 미만 발생분은 제61조 제2항 촉진 대상이 아니다
            assertThat(s).as(name).isEmpty();
            assertThat(row.subList(7, 11)).allMatch(String::isEmpty);
            return;
        }
        assertThat(s).as(name).isPresent();
        assertThat(s.get().firstNoticeFrom()).as("1차 통지 시작일").isEqualTo(LocalDate.parse(row.get(6)));
        assertThat(s.get().firstNoticeTo()).as("1차 통지 마감일").isEqualTo(LocalDate.parse(row.get(7)));
        assertThat(s.get().replyDeadline(LocalDate.parse(row.get(8)))).as("사용 시기 제출 마감일")
                .isEqualTo(LocalDate.parse(row.get(9)));
        assertThat(s.get().secondNoticeDeadline()).as("2차 통지 마감일").isEqualTo(LocalDate.parse(row.get(10)));
    }
}
