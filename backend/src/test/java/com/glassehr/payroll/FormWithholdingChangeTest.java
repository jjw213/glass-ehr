package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.glassehr.form.FormRequestApprovedEvent;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 원천징수 비율 변경 신청(#512)을 tests/legal-fixtures/payroll-withholding-change.csv 정답(Codex 법령 데이터 PR #543,
 * 사람 승인)으로 검증한다. 근거: 소득세법 시행령 제194조제1항·제3항·제4항, 시행규칙 별지 제24호의2서식, 소득세법 제5조제1항.
 */
class FormWithholdingChangeTest {
    private static final String FIXTURE = "tests/legal-fixtures/payroll-withholding-change.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_income_tax.sql";
    private static final List<String> HEADER = List.of("신청일", "조정희망일", "지급일", "종전비율", "신청비율", "직전변경일",
            "과세기간종료일", "변경허용여부", "기대적용비율", "출처", "검증일");
    private static final String KEY = IncomeTaxCalculator.RATIO_KEY_PREFIX;

    private final FormWithholdingStore requests = mock(FormWithholdingStore.class);
    private final PayEmpInfoStore store = mock(PayEmpInfoStore.class);
    private final PayEmpInfoService info = mock(PayEmpInfoService.class);
    private final IncomeTaxStore taxes = mock(IncomeTaxStore.class);
    private final LegalRateService legalRates = mock(LegalRateService.class);
    private final FormAccountChange accounts = mock(FormAccountChange.class);
    private final FormWithholdingChange change =
            new FormWithholdingChange(requests, store, info, taxes, legalRates, accounts);

    @BeforeEach
    void rates() {
        List<String> keys = List.of(KEY + "100", KEY + "120", KEY + "80");
        when(taxes.ratioKeys()).thenReturn(keys);
        for (String k : keys) {
            BigDecimal v = new BigDecimal(k.substring(KEY.length()));
            when(legalRates.findEffective(eq(k), any())).thenAnswer(a -> ((LocalDate) a.getArgument(1))
                    .isBefore(LocalDate.of(2024, 3, 1)) ? Optional.empty()
                    : Optional.of(new LegalRateRow(k, LocalDate.of(2024, 3, 1), null, v, "PERCENT", "시행령 제194조", null)));
        }
        when(accounts.openDate(anyString(), any())).thenAnswer(a -> a.getArgument(1));
    }

    private static Path repoFile(String relative) {
        for (Path base : List.of(Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.exists(p)) return p;
        }
        throw new IllegalStateException(relative + " 없음");
    }

    private static List<String[]> rows() throws IOException {
        List<String> lines = Files.readAllLines(repoFile(FIXTURE), StandardCharsets.UTF_8).stream()
                .filter(l -> !l.isBlank()).toList();
        assertThat(List.of(lines.get(0).replace("﻿", "").split(","))).containsExactlyElementsOf(HEADER);
        return lines.subList(1, lines.size()).stream().map(l -> l.split(",", 10)).toList();
    }

    private static LocalDate day(String s) { return s.isEmpty() ? null : LocalDate.parse(s); }

    private static Map<String, Object> values(int ratio, LocalDate from) {
        return Map.of(FormWithholdingChange.RATIO, String.valueOf(ratio), FormWithholdingChange.FROM, from.toString());
    }

    private static FormRequestApprovedEvent event(int ratio, LocalDate from) {
        return new FormRequestApprovedEvent("E01", 7, 1, "WHT", 3, "PAY_WITHHOLDING", 5, values(ratio, from));
    }

    @Test
    void seedHasFixtureRatioKeys() throws IOException {
        String seed = Files.readString(repoFile(SEED), StandardCharsets.UTF_8);
        for (String r : List.of("80", "100", "120")) {
            assertThat(seed).contains("'" + KEY + r + "'");
        }
    }

    @Test
    void fixtureCases() throws IOException {
        List<String[]> rows = rows();
        assertThat(rows).hasSize(15);
        for (String[] c : rows) {
            reset(requests, store, info);
            LocalDate submit = day(c[0]), desired = day(c[1]), pay = day(c[2]), lastChange = day(c[5]);
            int prior = Integer.parseInt(c[3]), requested = Integer.parseInt(c[4]), expected = Integer.parseInt(c[8]);
            boolean allowed = "Y".equals(c[7]);
            String label = String.join(",", List.of(c).subList(0, 9));
            assertThat(day(c[6])).as(label).isEqualTo(LocalDate.of(desired.getYear(), 12, 31));
            assertThat(c[9]).as(label).contains("law.go.kr").endsWith(",2026-12-31");
            assertThat(FormWithholdingChange.changeAllowed(lastChange, desired)).as(label).isEqualTo(allowed);

            // 이력: 직전 변경일(없으면 오래전)부터 종전 비율. 가족 수는 그대로 옮겨야 한다.
            TaxFamily base = new TaxFamily(1, 5, 3, 1, prior,
                    lastChange == null ? LocalDate.of(2020, 1, 1) : lastChange, null);
            when(store.taxFamilies("E01", 5L)).thenReturn(List.of(base));
            when(requests.appliedFroms(eq("E01"), eq(5L), any()))
                    .thenReturn(lastChange == null ? List.of() : List.of(lastChange));
            when(requests.lock("E01", 5, 7)).thenReturn(new FormWithholdingStore.Row(7, null));
            List<TaxFamily> history = new ArrayList<>(List.of(base));
            if (allowed) {
                change.check("E01", 5, values(requested, desired), submit);
                TaxFamily created = new TaxFamily(2, 5, 3, 1, requested, desired, null);
                when(info.createTaxFamily("E01", "form-link", 5L, new TaxFamilyRequest(3, 1, requested, desired, null)))
                        .thenReturn(created);
                change.apply(event(requested, desired));
                verify(requests).applied("E01", 7, 2, desired, false);
                history.set(0, PayEmpInfoService.taxTo(base, desired.minusDays(1)));
                history.add(created);
            } else {
                assertThatThrownBy(() -> change.check("E01", 5, values(requested, desired), submit)).as(label)
                        .isInstanceOf(PayrollInputException.class).hasMessageContaining("같은 과세기간");
                assertThatThrownBy(() -> change.apply(event(requested, desired))).as(label)
                        .isInstanceOf(PayrollInputException.class);
                verify(info, never()).createTaxFamily(anyString(), anyString(), anyLong(), any());
            }
            // 급여 계산(PayCalcService)은 지급일에 유효한 행의 비율을 쓴다.
            assertThat(PayEmpInfoService.on(history, pay).orElseThrow().withholdingRatio()).as(label).isEqualTo(expected);
        }
    }

    @Test
    void appliedOnceAndShiftedPastClosedMonthKeepingFamily() {
        LocalDate requested = LocalDate.of(2027, 3, 1), open = LocalDate.of(2027, 4, 1);
        when(accounts.openDate("E01", requested)).thenReturn(open);
        when(requests.lock("E01", 5, 7)).thenReturn(new FormWithholdingStore.Row(7, null), new FormWithholdingStore.Row(7, 2L));
        when(requests.appliedFroms("E01", 5L, 7L)).thenReturn(List.of(LocalDate.of(2026, 3, 1)));
        when(store.taxFamilies("E01", 5L)).thenReturn(List.of(new TaxFamily(1, 5, 4, 2, 80, LocalDate.of(2026, 3, 1), null)));
        var req = ArgumentCaptor.forClass(TaxFamilyRequest.class);
        when(info.createTaxFamily(eq("E01"), eq("form-link"), eq(5L), req.capture()))
                .thenReturn(new TaxFamily(2, 5, 4, 2, 120, open, null));
        change.apply(event(120, requested));
        change.apply(event(120, requested));
        verify(info, times(1)).createTaxFamily(anyString(), anyString(), anyLong(), any());
        assertThat(req.getValue()).isEqualTo(new TaxFamilyRequest(4, 2, 120, open, null));
        verify(requests).applied("E01", 7, 2, open, true);
        verify(store, never()).taxFamilies(eq("E02"), any());
    }

    @Test
    void submitRejectsSameDayStartUnknownRatioAndMissingFamily() {
        LocalDate today = LocalDate.of(2027, 1, 10);
        when(requests.appliedFroms("E01", 5L, null)).thenReturn(List.of());
        when(store.taxFamilies("E01", 5L)).thenReturn(List.of());
        assertThatThrownBy(() -> change.check("E01", 5, values(80, today), today))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("다음 날");
        assertThatThrownBy(() -> change.check("E01", 5, values(90, today.plusDays(1)), today))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("고를 수 없는");
        assertThatThrownBy(() -> change.check("E01", 5, values(80, today.plusDays(1)), today))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("공제대상 가족 수");
    }

    @Test
    void payrollHistoryWithoutFormBlocksBothSubmissionAndApproval() throws IOException {
        for (String[] c : rows()) {
            if (!"N".equals(c[7])) continue;
            LocalDate last = day(c[5]), from = day(c[1]);
            int prior = Integer.parseInt(c[3]), requested = Integer.parseInt(c[4]);
            when(store.taxFamilies("E01", 5L)).thenReturn(List.of(
                    new TaxFamily(1, 5, 2, 1, requested, last.minusYears(1), last.minusDays(1)),
                    new TaxFamily(2, 5, 2, 1, prior, last, last),
                    new TaxFamily(3, 5, 3, 1, prior, last.plusDays(1), null)));
            when(requests.lock("E01", 5, 7)).thenReturn(new FormWithholdingStore.Row(7, null));
            assertThatThrownBy(() -> change.check("E01", 5, values(requested, from), day(c[0])))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("같은 과세기간");
            assertThatThrownBy(() -> change.apply(event(requested, from)))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("같은 과세기간");
        }
        verify(info, never()).createTaxFamily(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void familyOnlyChangeKeepsStandardRatio() {
        LocalDate start = LocalDate.of(2026, 1, 1);
        when(store.taxFamilies("E01", 5L)).thenReturn(List.of(
                new TaxFamily(1, 5, 2, 1, null, start, start),
                new TaxFamily(2, 5, 3, 1, 100, start.plusDays(1), null)));
        change.check("E01", 5, values(80, LocalDate.of(2026, 3, 1)), LocalDate.of(2026, 2, 28));
    }

    @Test
    void laterChangeInSameYearAlsoBlocks() {
        LocalDate today = LocalDate.of(2027, 1, 10);
        when(requests.appliedFroms("E01", 5L, null)).thenReturn(List.of(LocalDate.of(2027, 6, 1)));
        assertThatThrownBy(() -> change.check("E01", 5, values(80, LocalDate.of(2027, 2, 1)), today))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("같은 과세기간");
    }

    @Test
    void fieldsComeFromLegalRateAndCancelIsHeld() {
        var fields = change.fields(LocalDate.of(2027, 1, 1));
        assertThat(fields.get(0).type()).isEqualTo(FieldType.SELECT);
        assertThat(fields.get(0).options()).extracting(o -> o.value()).containsExactly("80", "100", "120");
        assertThat(fields.get(1).key()).isEqualTo(FormWithholdingChange.FROM);
        assertThatThrownBy(() -> change.fields(LocalDate.of(2024, 2, 29))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(change::cancel).isInstanceOf(PayrollInputException.class).hasMessageContaining("공식 해석");
    }
}
