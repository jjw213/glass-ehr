package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayCalcEngine.Ledger;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.InsuranceProfile;
import com.glassehr.payroll.PayRunStore.Target;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * 급여 계산의 4대보험 연결(#418): 신고 이력 → 자격 상태, 원장 정산 금액, 경고. 보험료 금액 자체의 정답은
 * {@link SocialInsuranceFixtureTest}(tests/legal-fixtures/social-insurance-premium.csv)가 검증한다. 여기서는 계산기 결과를
 * 그대로 옮기는지만 본다(법정 수치를 새로 쓰지 않는다).
 */
class PayCalcInsuranceTest {

    private static final YearMonth MONTH = YearMonth.of(2026, 3);
    private static final String STABILITY = "EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150";
    private static final InsuranceProfile PROFILE = new InsuranceProfile(1L, LocalDate.of(1990, 5, 5), 2400);
    private static final Target TARGET = new Target(1L, LocalDate.of(2024, 1, 1), null, false, false, false);

    private static Function<String, Optional<BigDecimal>> rates() throws IOException {
        return SocialInsuranceFixtureTest.withTestUnit(SocialInsuranceFixtureTest.seedRates(), MONTH.atEndOfMonth());
    }

    @Test
    void 국민연금은_합계를_절사하고_근로자_몫을_뺀_나머지를_사용자_부담으로_한다() throws IOException {
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(637_000, MONTH.atDay(1)),
                PROFILE, Map.of(), rates(), STABILITY, warnings);
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance)
                .containsExactly("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT");
        // 637,000 × 4.75% = 30,257.5 → 근로자 30,250, 합계 637,000 × 9.5% = 60,515 → 60,510, 사용자 = 60,510 − 30,250
        assertThat(rows.get(0).premium()).isEqualTo(30_250L);
        assertThat(rows.get(0).employerAmount()).isEqualTo(30_260L);
        assertThat(warnings).isEmpty();
    }

    @Test
    void 고용보험_신고가_없으면_입사일_취득과_그_달_과세_급여로_계산한다() throws IOException {
        var health = List.of(ins("NATIONAL_PENSION", "ACQUIRED", 3_000_000L, MONTH.minusMonths(1).atDay(1)),
                ins("HEALTH", "ACQUIRED", 3_000_000L, MONTH.minusMonths(1).atDay(1)));
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var withPay = PayCalcService.insurances(TARGET, MONTH, health, PROFILE, Map.of(), testRates(), STABILITY,
                2_500_000L, warnings);
        var expected = PayCalcService.insurances(TARGET, MONTH,
                List.of(health.get(0), health.get(1), ins("EMPLOYMENT", "ACQUIRED", 2_500_000L, TARGET.hireDate())),
                PROFILE, Map.of(), testRates(), STABILITY, new ArrayList<>());
        assertThat(withPay).filteredOn(r -> r.insurance().equals("EMPLOYMENT")).singleElement().satisfies(r -> {
            var want = expected.stream().filter(e -> e.insurance().equals("EMPLOYMENT")).findFirst().orElseThrow();
            assertThat(r.premium()).isEqualTo(want.premium()).isPositive();
            assertThat(r.employerAmount()).isEqualTo(want.employerAmount());
            assertThat(r.basisText()).contains("과세 급여");
        });
        assertThat(warnings).isEmpty();
        // 급여가 없는 달은 만들지 않는다
        assertThat(PayCalcService.insurances(TARGET, MONTH, health, PROFILE, Map.of(), testRates(), STABILITY, 0L,
                new ArrayList<>())).noneMatch(r -> r.insurance().equals("EMPLOYMENT"));
    }

    @Test
    void 회사_설정이_과세_급여_기준이면_신고_금액_대신_그_달_과세_급여로_공제한다() throws IOException {
        var declared = allAcquired(3_000_000, MONTH.minusMonths(1).atDay(1));
        Function<String, String> same = k -> k;
        var payBased = PayCalcService.insurances(TARGET, MONTH, declared, PROFILE, Map.of(), rates(), STABILITY,
                2_500_000L, same, new ArrayList<>(), false, java.util.Set.of("HEALTH", "LONG_TERM_CARE", "EMPLOYMENT"));
        var asIfDeclared = PayCalcService.insurances(TARGET, MONTH, allAcquired(2_500_000, MONTH.minusMonths(1).atDay(1)),
                PROFILE, Map.of(), rates(), STABILITY, new ArrayList<>());
        var declaredOnly = PayCalcService.insurances(TARGET, MONTH, declared, PROFILE, Map.of(), rates(), STABILITY,
                2_500_000L, new ArrayList<>());
        for (String k : List.of("HEALTH", "LONG_TERM_CARE", "EMPLOYMENT")) {
            var got = payBased.stream().filter(r -> r.insurance().equals(k)).findFirst().orElseThrow();
            var want = asIfDeclared.stream().filter(r -> r.insurance().equals(k)).findFirst().orElseThrow();
            assertThat(got.premium()).as(k).isEqualTo(want.premium()).isPositive();
            assertThat(got.basisText()).as(k).contains("과세 급여 기준");
        }
        // 국민연금은 설정하지 않았으니 신고 기준 그대로
        assertThat(payBased.get(0).premium()).isEqualTo(declaredOnly.get(0).premium());
    }

    @Test
    void 고용보험_적용_제외_신고가_있으면_입사일_취득으로_채우지_않는다() throws IOException {
        var rows = PayCalcService.insurances(TARGET, MONTH, List.of(ins("EMPLOYMENT", "EXEMPT", null, MONTH.atDay(1))),
                PROFILE, Map.of(), testRates(), STABILITY, 2_500_000L, new ArrayList<>());
        assertThat(rows).singleElement().satisfies(r -> assertThat(r.exempt()).isTrue());
    }

    @Test
    void 장기요양_신고에_금액이_없으면_건강보험_신고_금액으로_계산한다() throws IOException {
        LocalDate acquire = MONTH.minusMonths(1).atDay(1);
        var both = List.of(ins("HEALTH", "ACQUIRED", 3_000_000L, acquire), ins("LONG_TERM_CARE", "ACQUIRED", null, acquire));
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.insurances(TARGET, MONTH, both, PROFILE, Map.of(), rates(), STABILITY, warnings);
        var healthOnly = PayCalcService.insurances(TARGET, MONTH, List.of(both.get(0)), PROFILE, Map.of(), rates(),
                STABILITY, new ArrayList<>());
        assertThat(warnings).noneMatch(w -> w.code().equals("INSURANCE_BASE_MISSING"));
        assertThat(rows.get(1).insurance()).isEqualTo("LONG_TERM_CARE");
        assertThat(rows.get(1).premium()).isEqualTo(healthOnly.get(1).premium()).isPositive();
        assertThat(rows.get(1).basisText()).contains("건강보험 신고 금액");
    }

    @Test
    void 재취득_전_장기요양은_상실_전_건강보험_금액을_쓴다() throws IOException {
        var history = new ArrayList<>(healthHistory());
        history.add(ins("HEALTH", "ACQUIRED", 4_000_000L, MONTH.atDay(20)));
        history.add(ins("LONG_TERM_CARE", "ACQUIRED", null, history.get(0).eventDate()));
        history.add(ins("LONG_TERM_CARE", "LOST", null, MONTH.atDay(15)));
        history.add(ins("LONG_TERM_CARE", "ACQUIRED", null, MONTH.atDay(20)));
        var rows = PayCalcService.insurances(TARGET, MONTH, history, PROFILE, Map.of(), rates(), STABILITY,
                new ArrayList<>());
        var expected = PayCalcService.insurances(TARGET, MONTH, healthHistory(), PROFILE, Map.of(), rates(),
                STABILITY, new ArrayList<>());
        assertThat(rows).filteredOn(r -> r.insurance().equals("LONG_TERM_CARE")).singleElement()
                .satisfies(r -> assertThat(r.premium()).isEqualTo(expected.get(1).premium()).isPositive());
    }

    @Test
    void 고용보험_기본_상실은_실제_상실_신고_누락을_가리지_않는다() throws IOException {
        var retired = new Target(1L, TARGET.hireDate(), MONTH.atDay(14), false, true, false);
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.insurances(retired, MONTH,
                List.of(ins("HEALTH", "ACQUIRED", 3_000_000L, TARGET.hireDate())), PROFILE, Map.of(),
                testRates(), STABILITY, 2_500_000L, warnings);
        assertThat(rows).anyMatch(r -> r.insurance().equals("EMPLOYMENT"));
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).contains("INSURANCE_LOSS_MISSING");
    }

    /** 시드에 아직 없는 고용보험 끝수·상실월 키는 연결 검증용 가상 값으로만 준다. */
    private static Function<String, Optional<BigDecimal>> testRates() throws IOException {
        var seeded = rates();
        return key -> "EMPLOYMENT_LOSS_LOOKBACK_DAYS".equals(key) ? Optional.of(BigDecimal.ONE) : seeded.apply(key);
    }

    private static List<Insurance> healthHistory() {
        LocalDate acquire = MONTH.minusMonths(2).atDay(1);
        return List.of(new Insurance(1L, 1L, "HEALTH", "ACQUIRED", 3_000_000L,
                acquire, acquire, MONTH.atDay(14), null),
                ins("HEALTH", "LOST", null, MONTH.atDay(15)));
    }

    @Test
    void 상실_전날까지_유효한_금액으로_건강보험과_장기요양을_계산한다() throws IOException {
        var rows = PayCalcService.insurances(TARGET, MONTH, healthHistory(), PROFILE, Map.of(),
                rates(), STABILITY, new ArrayList<>());
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance).containsExactly("HEALTH", "LONG_TERM_CARE");
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.premium()).isPositive();
            assertThat(r.employerAmount()).isPositive();
        });
    }

    @Test
    void 상실_다음달은_기준금액과_요율_없이_환급액만_반영한다() {
        var next = MONTH.plusMonths(1);
        var retired = new Target(1L, TARGET.hireDate(), MONTH.atDay(14), false, true, false);
        assertThat(PayCalcService.insuranceStatus(healthHistory(), next).base()).isNull();
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.insurances(retired, next, healthHistory(), PROFILE,
                Map.of("HEALTH_SETTLE", List.of(new Ledger(1, -1000L, null))),
                key -> { throw new AssertionError(key); }, STABILITY, warnings);
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.insurance()).isEqualTo("HEALTH");
            assertThat(r.baseApplied()).isZero();
            assertThat(r.premium()).isZero();
            assertThat(r.employerAmount()).isZero();
            assertThat(r.settleAmount()).isEqualTo(-1000L);
            assertThat(r.employeeAmount()).isEqualTo(-1000L);
        });
        assertThat(warnings).noneMatch(w -> w.code().equals("INSURANCE_BASE_MISSING"));
    }

    @Test
    void 월중_상실_후_재취득해도_이전_기간의_보험료와_정산을_보존한다() throws IOException {
        var history = new ArrayList<>(allAcquired(3_000_000, MONTH.minusMonths(2).atDay(1)));
        for (String kind : List.of("NATIONAL_PENSION", "HEALTH", "EMPLOYMENT")) {
            history.add(ins(kind, "LOST", null, MONTH.atDay(10)));
        }
        var ledger = Map.of("HEALTH_SETTLE", List.of(new Ledger(1, 500L, null)));
        // 시드에 없는 고용보험 상실월 키는 이력 연결 검증용 가상 값으로만 제공한다.
        var seeded = rates();
        Function<String, Optional<BigDecimal>> testRates = key -> "EMPLOYMENT_LOSS_LOOKBACK_DAYS".equals(key)
                ? Optional.of(BigDecimal.ONE) : seeded.apply(key);
        var before = PayCalcService.insurances(TARGET, MONTH, history, PROFILE, ledger, testRates, STABILITY,
                new ArrayList<>());
        assertThat(before).hasSize(4).allSatisfy(row -> {
            assertThat(row.premium()).isPositive();
            assertThat(row.employerAmount()).isPositive();
        });
        history.addAll(allAcquired(4_000_000, MONTH.atDay(20)));
        assertThat(PayCalcService.insurances(TARGET, MONTH, history, PROFILE, ledger, testRates, STABILITY,
                new ArrayList<>())).isEqualTo(before);
    }

    @Test
    void 고용보험_끝수_단위가_없으면_저장하지_않고_경고한다() throws IOException {
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var rates = rates();
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_123, MONTH.atDay(1)),
                PROFILE, Map.of(), key -> "EMPLOYMENT_PREMIUM_TRUNC_UNIT".equals(key)
                        ? Optional.empty() : rates.apply(key), STABILITY, warnings);
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance)
                .containsExactly("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE");
        assertThat(warnings).singleElement().satisfies(w -> {
            assertThat(w.code()).isEqualTo("INSURANCE_RATE_MISSING");
            assertThat(w.message()).contains("EMPLOYMENT_PREMIUM_TRUNC_UNIT");
        });
    }

    @Test
    void 다음달_장기요양_제외_신고는_이번달_건강보험_자격_대체에_영향이_없다() throws IOException {
        var health = ins("HEALTH", "ACQUIRED", 3_000_000L, MONTH.atDay(1));
        var future = ins("LONG_TERM_CARE", "EXEMPT", null, MONTH.plusMonths(1).atDay(1));
        var rows = PayCalcService.insurances(TARGET, MONTH, List.of(health, future), PROFILE, Map.of(),
                rates(), STABILITY, new ArrayList<>());
        assertThat(rows).filteredOn(r -> r.insurance().equals("LONG_TERM_CARE"))
                .singleElement().satisfies(r -> assertThat(r.premium()).isPositive());
    }

    @Test
    void 사건일과_적용_시작일이_다르면_새_금액은_적용월부터_쓴다() {
        LocalDate acquire = MONTH.minusMonths(1).atDay(1);
        Insurance change = new Insurance(2L, 1L, "HEALTH", "ACQUIRED", 3_000_000L,
                MONTH.atDay(1), MONTH.plusMonths(1).atDay(1), null, null);
        var history = List.of(ins("HEALTH", "ACQUIRED", 2_000_000L, acquire), change);
        assertThat(PayCalcService.insuranceStatus(history, MONTH))
                .isEqualTo(new PayCalcService.InsuranceStatus(acquire, null, 2_000_000L, false));
        assertThat(PayCalcService.insuranceStatus(history, MONTH.plusMonths(1)))
                .isEqualTo(new PayCalcService.InsuranceStatus(acquire, null, 3_000_000L, false));
        assertThat(PayCalcService.insuranceStatus(List.of(change), MONTH))
                .isEqualTo(new PayCalcService.InsuranceStatus(MONTH.atDay(1), null, null, false));
    }

    @Test
    void 신고_종료일까지_금액을_쓰고_다음달에는_자격만_유지하고_경고한다() throws IOException {
        LocalDate acquire = MONTH.minusMonths(2).atDay(1);
        var history = List.of(new Insurance(1L, 1L, "HEALTH", "ACQUIRED", 3_000_000L,
                acquire, acquire, MONTH.atEndOfMonth(), null));
        assertThat(PayCalcService.insuranceStatus(history, MONTH).base()).isEqualTo(3_000_000L);
        YearMonth next = MONTH.plusMonths(1);
        assertThat(PayCalcService.insuranceStatus(history, next))
                .isEqualTo(new PayCalcService.InsuranceStatus(acquire, null, null, false));

        var warnings = new ArrayList<PayCalcEngine.Warning>();
        assertThat(PayCalcService.insurances(TARGET, next, history, PROFILE, Map.of(), rates(), STABILITY, warnings))
                .isEmpty();
        assertThat(warnings).anyMatch(w -> w.code().equals("INSURANCE_BASE_MISSING")
                && w.message().contains("건강보험"));
    }

    private static Insurance ins(String kind, String status, Long base, LocalDate event) {
        return new Insurance(1L, 1L, kind, status, base, event, event, null, null);
    }

    private static List<Insurance> allAcquired(long base, LocalDate acquire) {
        return List.of(ins("NATIONAL_PENSION", "ACQUIRED", base, acquire), ins("HEALTH", "ACQUIRED", base, acquire),
                ins("EMPLOYMENT", "ACQUIRED", base, acquire));
    }

    private static SocialInsuranceCalculator.Premium expected(SocialInsuranceCalculator.Kind kind, long base,
            LocalDate acquire, LocalDate loss) throws IOException {
        return SocialInsuranceCalculator.calculate(kind, MONTH, new SocialInsuranceCalculator.Person(base, acquire,
                loss, PROFILE.birthDate(), null, PROFILE.weeklyContractMinutes()), rates(), STABILITY);
    }

    @Test
    void 네_보험을_계산하고_장기요양은_건강보험_자격을_쓴다() throws IOException {
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        LocalDate acquire = LocalDate.of(2024, 1, 1);
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_000, acquire), PROFILE, Map.of(),
                rates(), STABILITY, warnings);
        assertThat(warnings).isEmpty();
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance)
                .containsExactly("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT");
        for (PayCalcStore.InsuranceRow r : rows) {
            var e = expected(SocialInsuranceCalculator.Kind.valueOf(r.insurance()), 3_000_000, acquire, null);
            assertThat(r.premium()).isEqualTo(e.employee()).isPositive();
            assertThat(r.employerAmount()).isEqualTo(e.employer());
            assertThat(r.employeeAmount()).isEqualTo(r.premium());
        }
    }

    @Test
    void 정산_금액은_근로자_공제에_더하고_환급은_뺀다() throws IOException {
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        Map<String, List<Ledger>> ledger = Map.of("HEALTH_SETTLE", List.of(new Ledger(1, 12_340L, null)),
                "LONG_TERM_CARE_SETTLE", List.of(new Ledger(2, -1_000L, null), new Ledger(3, 300L, null)));
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_000, LocalDate.of(2024, 1, 1)),
                PROFILE, ledger, rates(), STABILITY, warnings);
        var health = rows.stream().filter(r -> r.insurance().equals("HEALTH")).findFirst().orElseThrow();
        assertThat(health.settleAmount()).isEqualTo(12_340L);
        assertThat(health.employeeAmount()).isEqualTo(health.premium() + 12_340L);
        var ltc = rows.stream().filter(r -> r.insurance().equals("LONG_TERM_CARE")).findFirst().orElseThrow();
        assertThat(ltc.employeeAmount()).isEqualTo(ltc.premium() - 700L);
    }

    @Test
    void 기준_금액_변경은_취득일을_바꾸지_않고_월중_상실을_반영한다() throws IOException {
        LocalDate acquire = LocalDate.of(2026, 2, 10);
        LocalDate change = LocalDate.of(2026, 3, 1);
        LocalDate loss = LocalDate.of(2026, 3, 16);
        List<Insurance> history = List.of(ins("NATIONAL_PENSION", "ACQUIRED", 2_000_000L, acquire),
                new Insurance(2L, 1L, "NATIONAL_PENSION", "ACQUIRED", 2_500_000L, change, change, null, null),
                ins("NATIONAL_PENSION", "LOST", null, loss));
        var status = PayCalcService.insuranceStatus(history, MONTH);
        assertThat(status).isEqualTo(new PayCalcService.InsuranceStatus(acquire, loss, 2_500_000L, false));
        // 3월 2일 이후 상실: 상실일 전날이 3월이라 3월분 부과(국민연금법 제17조제1항).
        var rows = PayCalcService.insurances(TARGET, MONTH, history, PROFILE, Map.of(), rates(), STABILITY,
                new ArrayList<>());
        var e = expected(SocialInsuranceCalculator.Kind.NATIONAL_PENSION, 2_500_000, acquire, loss);
        assertThat(rows.get(0).premium()).isEqualTo(e.employee()).isPositive();
    }

    @Test
    void 월중_취득은_그_달_미부과로_행을_남긴다() throws IOException {
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_000, LocalDate.of(2026, 3, 2)),
                PROFILE, Map.of(), rates(), STABILITY, new ArrayList<>());
        assertThat(rows).hasSize(4).allSatisfy(r -> {
            assertThat(r.premium()).isZero();
            assertThat(r.employerAmount()).isZero();
            assertThat(r.exempt()).isFalse();
        });
    }

    @Test
    void 적용_제외_신고는_제외로_남기고_자격_이력이_없으면_경고한다() throws IOException {
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        LocalDate d = LocalDate.of(2024, 1, 1);
        var rows = PayCalcService.insurances(TARGET, MONTH, List.of(ins("NATIONAL_PENSION", "EXEMPT", null, d)),
                PROFILE, Map.of("EMPLOYMENT_SETTLE", List.of(new Ledger(1, 500L, null))), rates(), STABILITY,
                warnings);
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.insurance()).isEqualTo("NATIONAL_PENSION");
            assertThat(r.exempt()).isTrue();
            assertThat(r.employeeAmount()).isZero();
        });
        assertThat(warnings).extracting(PayCalcEngine.Warning::code)
                .containsExactlyInAnyOrder("INSURANCE_SETTLE_UNAPPLIED", "INSURANCE_INFO_MISSING");
    }

    @Test
    void 기준값이_없는_보험은_제외하고_규모_구간이_없는_고용보험은_계산한다() throws IOException {
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        Function<String, Optional<BigDecimal>> base = rates();
        Function<String, Optional<BigDecimal>> noHealth = k -> k.startsWith("HEALTH_PREMIUM_MAX") ? Optional.empty()
                : base.apply(k);
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_000, LocalDate.of(2024, 1, 1)),
                PROFILE, Map.of(), noHealth, null, warnings);
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance).containsExactly("NATIONAL_PENSION", "EMPLOYMENT");
        // 건강보험·장기요양은 그 달 기준값 없음, 고용보험은 회사 설정(규모 구간) 안내
        assertThat(warnings).extracting(PayCalcEngine.Warning::code)
                .containsExactly("INSURANCE_RATE_MISSING", "INSURANCE_RATE_MISSING", "STABILITY_TIER_MISSING");
        assertThat(warnings.get(2).message()).contains("회사 설정", "고용안정·직업능력개발 보험료 구간");
    }

    @Test
    void 그_달_기준값이_없으면_그_보험만_경고하고_규모_구간이_없으면_고용보험은_회사_부담_고용안정분만_뺀다() throws IOException {
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        Function<String, Optional<BigDecimal>> base = rates();
        Function<String, Optional<BigDecimal>> noHealth = k -> k.startsWith("HEALTH_PREMIUM_MAX") ? Optional.empty()
                : base.apply(k);
        var rows = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_000, LocalDate.of(2024, 1, 1)),
                PROFILE, Map.of(), noHealth, null, null, k -> "이름(" + k + ")", warnings);
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance).containsExactly("NATIONAL_PENSION", "EMPLOYMENT");
        // 건강보험·장기요양은 기준값 없음(코드 대신 이름), 고용보험은 확인 사항만
        assertThat(warnings).extracting(PayCalcEngine.Warning::code)
                .containsExactly("INSURANCE_RATE_MISSING", "INSURANCE_RATE_MISSING", "STABILITY_TIER_MISSING");
        assertThat(warnings.get(0).message()).contains("법령 기준값이 없어", "이름(HEALTH_PREMIUM_MAX)");
        assertThat(warnings.get(2).note()).isTrue();
        assertThat(warnings.get(2).message()).contains("회사 설정", "고용안정·직업능력개발 보험료 구간");
        // 근로자 공제는 구간과 무관, 회사 부담은 실업급여분만(구간을 고르면 고용안정분이 더해진다)
        var withTier = PayCalcService.insurances(TARGET, MONTH, allAcquired(3_000_000, LocalDate.of(2024, 1, 1)),
                PROFILE, Map.of(), base, STABILITY, new ArrayList<>());
        var emp = rows.get(1);
        var full = withTier.stream().filter(r -> r.insurance().equals("EMPLOYMENT")).findFirst().orElseThrow();
        assertThat(emp.premium()).isEqualTo(full.premium()).isPositive();
        assertThat(emp.employerAmount()).isPositive().isLessThan(full.employerAmount());
        assertThat(emp.basisText()).contains("고용안정·직업능력개발 미포함");
    }

    @Test
    void 퇴직자에_상실_이력이_없으면_경고한다() throws IOException {
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        Target retired = new Target(1L, LocalDate.of(2024, 1, 1), LocalDate.of(2026, 3, 20), false, true, false);
        PayCalcService.insurances(retired, MONTH, allAcquired(3_000_000, LocalDate.of(2024, 1, 1)), PROFILE,
                Map.of(), rates(), STABILITY, warnings);
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).contains("INSURANCE_LOSS_MISSING");
    }

    @Test
    void 상실_뒤에_적용되는_금액_변경은_재취득이_아니다() {
        LocalDate acquire = MONTH.minusMonths(2).atDay(1);
        LocalDate loss = MONTH.atDay(15);
        var change = new Insurance(2L, 1L, "HEALTH", "ACQUIRED", 300L,
                MONTH.atDay(1), MONTH.plusMonths(1).atDay(1), null, null);
        var history = List.of(ins("HEALTH", "LOST", null, loss), change,
                ins("HEALTH", "ACQUIRED", 100L, acquire));
        var status = PayCalcService.insuranceStatus(history, MONTH.plusMonths(1));
        assertThat(status.acquire()).isEqualTo(acquire);
        assertThat(status.loss()).isEqualTo(loss);

        var earlier = ins("HEALTH", "ACQUIRED", 200L, MONTH.atDay(10));
        assertThat(PayCalcService.insuranceStatus(List.of(change, earlier), MONTH.plusMonths(1)).base())
                .isEqualTo(300L);
    }
}
