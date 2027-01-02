package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.YeDeductionService.DeductionReq;
import com.glassehr.payroll.YeDeductionService.DependentReq;
import com.glassehr.payroll.YeDeductionService.DistinctReq;
import com.glassehr.payroll.YeDeductionService.EvidenceUpload;
import com.glassehr.payroll.YeDeductionService.Sheet;
import com.glassehr.payroll.YeDeductionService.Warning;
import com.glassehr.payroll.YeDeductionStore.Deduction;
import com.glassehr.payroll.YeDeductionStore.Dependent;
import com.glassehr.payroll.YeDeductionStore.Evidence;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** #564 공제 자료·증빙: 항목별 입력 검증, 증빙 중복·이중 계상, 부양가족 중복, 기준판 한도 경고, 수정 이력, 본인 한정. */
class YeDeductionServiceTest {
    YearEndSettlementStore targets = mock(YearEndSettlementStore.class);
    YeDeductionStore store = mock(YeDeductionStore.class);
    YearEndSettlementRates rates = mock(YearEndSettlementRates.class);
    PrivacyAccessLogger privacy = mock(PrivacyAccessLogger.class);
    YeDeductionService service = new YeDeductionService(targets, store, rates, privacy);

    AuthUser emp = new AuthUser("T001", "C001", "C001", "emp7", 7L, Set.of("EMPLOYEE"), Set.of(), Set.of(),
            "127.0.0.1");
    AuthUser admin = new AuthUser("T001", "C001", "C001", "payclose1", null, Set.of("PAY_CLOSE"),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    static Target target(String stage, boolean excluded) {
        return new Target(1, 2026, 7, "E7", "가짜칠", "CONTINUING", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31), stage, excluded, null);
    }

    static final Target T = target("DRAFT", false);
    static final LocalDate JAN = LocalDate.of(2026, 1, 5);
    static final LocalDate DEC = LocalDate.of(2026, 12, 31);

    static Deduction ded(long id, String cat, String kind, Long depId, String payee, long amount, String distinct) {
        return new Deduction(id, 1, cat, kind, depId, payee, null, JAN, DEC, amount, null, null, "MANUAL", distinct,
                null);
    }

    static Evidence ev(long id, long total, long allocated) {
        return new Evidence(id, 1, "가짜병원", "D-1", total, "a.pdf", "application/pdf", "abc", allocated, "emp7",
                LocalDateTime.of(2027, 1, 10, 9, 0));
    }

    static DeductionReq req(String cat, String kind, long amount) {
        return new DeductionReq(cat, kind, null, "가짜보험", null, JAN, DEC, amount, null, null, null);
    }

    @BeforeEach void setUp() {
        when(store.lockTarget(eq("C001"), anyLong())).thenReturn(true);
        when(targets.target("C001", 1L)).thenReturn(Optional.of(T));
        when(targets.targetOf("C001", 2026, 7L)).thenReturn(Optional.of(T));
        when(store.insertDeduction(eq("C001"), any(), anyString())).thenReturn(30L);
        when(store.deduction("C001", 30L)).thenReturn(Optional.of(ded(30, "INSURANCE", "GENERAL", null, "가짜보험",
                500_000, null)));
    }

    // ---- 본인 한정 ----

    @Test void 본인_대상은_세션_사원으로만_찾는다() {
        assertThat(service.selfTarget(emp, 2026)).isEqualTo(T);
        verify(targets).targetOf("C001", 2026, 7L);
        assertThatThrownBy(() -> service.selfTarget(admin, 2026)).isInstanceOf(PayrollInputException.class);
    }

    @Test void 제외된_대상은_본인도_볼_수_없다() {
        when(targets.targetOf("C001", 2026, 7L)).thenReturn(Optional.of(target("DRAFT", true)));
        assertThatThrownBy(() -> service.selfTarget(emp, 2026)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("대상이 아니에요");
    }

    @Test void 관리자가_다른_법인_대상을_찾으면_없음과_조회로그() {
        when(targets.target("C001", 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.adminTarget(admin, 99L, "/p")).isInstanceOf(PayrollInputException.class);
        verify(privacy).log(admin, null, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.NOT_FOUND, "/p");
    }

    @Test void 남의_공제자료는_본인_대상으로_고치거나_지울_수_없다() {
        when(store.deduction("C001", 50L)).thenReturn(Optional.of(new Deduction(50, 2, "INSURANCE", "GENERAL", null,
                "가짜", null, JAN, DEC, 1, null, null, "MANUAL", null, null)));
        assertThatThrownBy(() -> service.deleteDeduction(emp, T, true, 50L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("찾을 수 없어요");
        verify(store, never()).deleteDeduction(anyString(), anyLong());
    }

    @Test void 남의_증빙_파일은_내려받을_수_없고_거부_로그를_남긴다() {
        when(store.evidence("C001", 5L)).thenReturn(Optional.of(new Evidence(5, 2, "x", null, 1, "a.pdf",
                "application/pdf", "s", 0, "u", LocalDateTime.now())));
        assertThatThrownBy(() -> service.evidenceFile(emp, T, 5L, "/f")).isInstanceOf(PayrollInputException.class);
        verify(privacy).log(emp, 7L, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD,
                PrivacyAccessLog.Result.DENIED, "/f");
        verify(store, never()).evidenceFile(anyString(), anyLong());
    }

    @Test void 본인_마감_뒤에는_본인은_못_고치고_관리자는_고친다() {
        Target closed = target("EMP_CLOSED", false);
        when(targets.target("C001", 1L)).thenReturn(Optional.of(closed));
        assertThatThrownBy(() -> service.saveDeduction(emp, closed, true, null, req("INSURANCE", "GENERAL", 500_000)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("작성 중인 정산만");
        assertThat(service.saveDeduction(admin, closed, false, null, req("INSURANCE", "GENERAL", 500_000)).dedId())
                .isEqualTo(30L);
        verify(store).hist(eq("C001"), eq(1L), eq("DEDUCTION"), eq(30L), eq("CREATE"), isNull(), anyString(),
                eq("관리자 대리 등록"), eq("payclose1"));
        when(targets.target("C001", 1L)).thenReturn(Optional.of(target("MGR_CLOSED", false)));
        assertThatThrownBy(() -> service.saveDeduction(admin, closed, false, null, req("INSURANCE", "GENERAL", 1)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test void 조회는_개인정보_조회_로그를_남긴다() {
        Sheet s = service.sheet(emp, T, true, "/me");
        assertThat(s.editable()).isTrue();
        verify(privacy).log(emp, 7L, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, "/me");
        service.history(admin, T, "/h");
        verify(privacy).log(admin, 7L, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, "/h");
    }

    // ---- 항목별 입력 검증 ----

    @Test void 항목별_세부구분_금액_기간을_검사한다() {
        assertThat(service.validate("C001", T, req("CARD", "CREDIT", 10_000), 0)).isEmpty();
        assertThat(service.validate("C001", T, req("NOPE", "X", 1), 0)).contains("공제 항목을 골라 주세요");
        assertThat(service.validate("C001", T, req("CARD", "GENERAL", 1), 0)).contains("세부 구분을 골라 주세요");
        assertThat(service.validate("C001", T, req("MEDICAL", "GENERAL", 0), 0)).contains("금액은 1원 이상이어야 해요");
        DeductionReq lastYear = new DeductionReq("EDUCATION", "SELF", null, "가짜학원", null, LocalDate.of(2025, 12, 31),
                LocalDate.of(2025, 12, 31), 1L, null, null, null);
        assertThat(service.validate("C001", T, lastYear, 0)).anyMatch(e -> e.contains("귀속연도(2026년) 안"));
        DeductionReq reversed = new DeductionReq("EDUCATION", "SELF", null, "가짜학원", null, DEC, JAN, 1L, null, null,
                null);
        assertThat(service.validate("C001", T, reversed, 0)).contains("사용 기간 종료일이 시작일보다 빨라요");
        DeductionReq badBiz = new DeductionReq("MEDICAL", "GENERAL", null, "가짜병원", "12-34", JAN, DEC, 1L, null, null,
                null);
        assertThat(service.validate("C001", T, badBiz, 0)).contains("지급처 사업자등록번호는 숫자 10자리로 써 주세요");
        DeductionReq okBiz = new DeductionReq("MEDICAL", "GENERAL", null, "가짜병원", "123-45-67890", JAN, DEC, 1L, null,
                null, null);
        assertThat(service.validate("C001", T, okBiz, 0)).isEmpty();
    }

    @Test void 기부금_이월은_기부_연도_안의_기간만() {
        DeductionReq carry = new DeductionReq("DONATION", "GENERAL", null, "가짜재단", null, LocalDate.of(2024, 3, 1),
                LocalDate.of(2024, 3, 1), 100_000L, 2024, null, null);
        assertThat(service.validate("C001", T, carry, 0)).isEmpty();
        DeductionReq wrongPeriod = new DeductionReq("DONATION", "GENERAL", null, "가짜재단", null, JAN, DEC, 1L, 2024,
                null, null);
        assertThat(service.validate("C001", T, wrongPeriod, 0)).anyMatch(e -> e.contains("기부 연도(2024년) 안"));
        DeductionReq future = new DeductionReq("DONATION", "GENERAL", null, "가짜재단", null, JAN, DEC, 1L, 2027, null,
                null);
        assertThat(service.validate("C001", T, future, 0)).anyMatch(e -> e.contains("귀속연도(2026년)까지"));
        DeductionReq notDonation = new DeductionReq("CARD", "CREDIT", null, "가짜카드", null, JAN, DEC, 1L, 2026, null,
                null);
        assertThat(service.validate("C001", T, notDonation, 0)).contains("기부 연도는 기부금에만 써요");
    }

    @Test void 다른_정산의_부양가족은_대상자로_못_쓴다() {
        when(store.dependent("C001", 9L)).thenReturn(Optional.of(new Dependent(9, 2, "SPOUSE", "가짜", JAN, true, false,
                false, false, "MANUAL")));
        DeductionReq r = new DeductionReq("MEDICAL", "GENERAL", 9L, "가짜병원", null, JAN, DEC, 1L, null, null, null);
        assertThat(service.validate("C001", T, r, 0)).contains("대상자(부양가족)를 찾을 수 없어요");
    }

    @Test void 공제_항목은_수정으로_바꿀_수_없다() {
        when(store.deduction("C001", 30L)).thenReturn(Optional.of(ded(30, "CARD", "CREDIT", null, "가짜", 1, null)));
        assertThatThrownBy(() -> service.saveDeduction(emp, T, true, 30L, req("MEDICAL", "GENERAL", 1)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("공제 항목은 바꿀 수 없어요");
    }

    // ---- 증빙 ----

    static final byte[] PDF = "%PDF-1.4 fake".getBytes(StandardCharsets.US_ASCII);

    @Test void 같은_증빙은_다시_올릴_수_없다() {
        when(store.sameEvidence(eq("C001"), eq(1L), anyString(), eq("가짜병원"), eq("D-1"))).thenReturn(Optional.of(5L));
        assertThatThrownBy(() -> service.addEvidence(emp, T, true,
                new EvidenceUpload("가짜병원", "D-1", 1000L, "a.pdf", PDF))).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("같은 증빙");
        verify(store, never()).insertEvidence(anyString(), anyLong(), any(), any(), anyLong(), any(), any(), any(),
                any(), any());
    }

    @Test void 증빙은_PDF_이미지만_받고_올리면_이력을_남긴다() {
        assertThatThrownBy(() -> service.addEvidence(emp, T, true,
                new EvidenceUpload("가짜병원", null, 1000L, "a.exe", new byte[] {1, 2, 3})))
                .isInstanceOf(PayrollInputException.class);
        when(store.sameEvidence(anyString(), anyLong(), anyString(), any(), any())).thenReturn(Optional.empty());
        when(store.insertEvidence(eq("C001"), eq(1L), eq("가짜병원"), isNull(), eq(1000L), anyString(),
                eq("application/pdf"), eq(PDF), anyString(), eq("emp7"))).thenReturn(5L);
        when(store.evidence("C001", 5L)).thenReturn(Optional.of(ev(5, 1000, 0)));
        assertThat(service.addEvidence(emp, T, true, new EvidenceUpload("가짜병원", null, 1000L, "a.pdf", PDF))
                .evidenceId()).isEqualTo(5L);
        verify(store).hist(eq("C001"), eq(1L), eq("EVIDENCE"), eq(5L), eq("CREATE"), isNull(), anyString(), isNull(),
                eq("emp7"));
    }

    @Test void 증빙에_연결한_금액_합계가_증빙_금액을_넘으면_거부() {
        when(store.evidence("C001", 5L)).thenReturn(Optional.of(ev(5, 100_000, 80_000)));
        when(store.allocated("C001", 5L, 0L)).thenReturn(80_000L);
        DeductionReq r = new DeductionReq("MEDICAL", "GENERAL", null, "가짜병원", null, JAN, DEC, 30_000L, null, 5L,
                null);
        assertThat(service.validate("C001", T, r, 0)).anyMatch(e -> e.contains("이중 계상"));
        DeductionReq fit = new DeductionReq("MEDICAL", "GENERAL", null, "가짜병원", null, JAN, DEC, 20_000L, null, 5L,
                null);
        assertThat(service.validate("C001", T, fit, 0)).isEmpty();
    }

    @Test void 연결된_공제자료가_있는_증빙은_지울_수_없다() {
        when(store.evidence("C001", 5L)).thenReturn(Optional.of(ev(5, 100_000, 1)));
        assertThatThrownBy(() -> service.deleteEvidence(emp, T, true, 5L)).isInstanceOf(PayrollInputException.class);
        verify(store, never()).deleteEvidence(anyString(), anyLong());
    }

    // ---- 중복·한도 경고 ----

    @Test void 같은_대상자_지급처_날짜_금액은_중복_후보이고_별개_사유로_풀린다() {
        List<Deduction> deds = List.of(ded(1, "MEDICAL", "GENERAL", null, "가짜 병원", 10_000, null),
                ded(2, "MEDICAL", "GENERAL", null, "가짜병원", 10_000, null));
        List<Warning> w = service.checks("C001", T, List.of(), deds, List.of(), true);
        assertThat(w).filteredOn(x -> x.code().equals("DUPLICATE_CANDIDATE")).hasSize(2)
                .allMatch(x -> x.level().equals("ERROR"));
        List<Deduction> confirmed = List.of(ded(1, "MEDICAL", "GENERAL", null, "가짜병원", 10_000, "두 번 진료"),
                ded(2, "MEDICAL", "GENERAL", null, "가짜병원", 10_000, "두 번 진료"));
        assertThat(service.checks("C001", T, List.of(), confirmed, List.of(), true))
                .noneMatch(x -> x.code().equals("DUPLICATE_CANDIDATE"));
    }

    @Test void 별개_거래_확인은_사유가_필요하고_이력에_남는다() {
        assertThatThrownBy(() -> service.confirmDistinct(emp, T, true, 30L, new DistinctReq(" ")))
                .isInstanceOf(PayrollInputException.class);
        service.confirmDistinct(emp, T, true, 30L, new DistinctReq("다른 날 같은 금액 진료"));
        verify(store).setDistinct("C001", 30L, "다른 날 같은 금액 진료", "emp7");
        verify(store).hist(eq("C001"), eq(1L), eq("DEDUCTION"), eq(30L), eq("DISTINCT"), anyString(), anyString(),
                eq("다른 날 같은 금액 진료"), eq("emp7"));
    }

    @Test void 다른_직원과_같은_부양가족_기본공제와_같은_증빙은_경고() {
        when(store.dependentClashes("C001", 1L)).thenReturn(List.of(
                new YeDeductionStore.DependentClash(3, 2, "E8", "가짜팔")));
        when(store.evidenceClashes("C001", 1L)).thenReturn(List.of(
                new YeDeductionStore.EvidenceClash(5, 2, "E8", "가짜팔")));
        List<Warning> self = service.checks("C001", T, List.of(), List.of(), List.of(), true);
        assertThat(self).extracting(Warning::code).containsExactly("DEPENDENT_DUPLICATE", "EVIDENCE_SHARED");
        // 직원 화면에는 다른 직원 이름·사번을 보이지 않는다.
        assertThat(self).noneMatch(x -> x.message().contains("가짜팔") || x.message().contains("E8"));
        List<Warning> adm = service.checks("C001", T, List.of(), List.of(), List.of(), false);
        assertThat(adm).allMatch(x -> x.message().contains("가짜팔(E8)"));
    }

    @Test void 같은_정산에_같은_부양가족은_두_번_등록할_수_없다() {
        when(store.dependents("C001", 1L)).thenReturn(List.of(new Dependent(3, 1, "SPOUSE", "가짜배우자",
                LocalDate.of(1990, 2, 28), true, false, false, false, "MANUAL")));
        assertThatThrownBy(() -> service.saveDependent(emp, T, true, null, new DependentReq("SPOUSE", "가짜배우자",
                LocalDate.of(1990, 2, 28), true, false, false, false))).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("이미 있어요");
    }

    @Test void 부양가족_입력을_검사하고_등록_이력을_남긴다() {
        assertThatThrownBy(() -> service.saveDependent(emp, T, true, null, new DependentReq("FRIEND", " ",
                LocalDate.of(2027, 1, 1), true, false, false, false))).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("관계를 골라 주세요").hasMessageContaining("이름을")
                .hasMessageContaining("귀속연도 뒤");
        Dependent saved = new Dependent(4, 1, "LINEAL_DESC", "가짜자녀", LocalDate.of(2024, 2, 29), true, false, false,
                false, "MANUAL");
        when(store.insertDependent(eq("C001"), any(), eq("emp7"))).thenReturn(4L);
        when(store.dependent("C001", 4L)).thenReturn(Optional.of(saved));
        assertThat(service.saveDependent(emp, T, true, null, new DependentReq("LINEAL_DESC", "가짜자녀",
                LocalDate.of(2024, 2, 29), null, null, null, null))).isEqualTo(saved);
        verify(store).hist(eq("C001"), eq(1L), eq("DEPENDENT"), eq(4L), eq("CREATE"), isNull(), anyString(), isNull(),
                eq("emp7"));
    }

    @Test void 공제자료가_걸린_부양가족은_지울_수_없다() {
        when(store.dependent("C001", 4L)).thenReturn(Optional.of(new Dependent(4, 1, "LINEAL_DESC", "가짜", JAN, true,
                false, false, false, "MANUAL")));
        when(store.deductionCountOf("C001", 4L)).thenReturn(1);
        assertThatThrownBy(() -> service.deleteDependent(emp, T, true, 4L)).isInstanceOf(PayrollInputException.class);
        verify(store, never()).deleteDependent(anyString(), anyLong());
    }

    @Test void 수정은_전후_값으로_이력을_남긴다() {
        Deduction before = ded(30, "INSURANCE", "GENERAL", null, "가짜보험", 100_000, null);
        Deduction after = ded(30, "INSURANCE", "GENERAL", null, "가짜보험", 500_000, null);
        when(store.deduction("C001", 30L)).thenReturn(Optional.of(before), Optional.of(after));
        service.saveDeduction(emp, T, true, 30L, req("INSURANCE", "GENERAL", 500_000));
        verify(store).updateDeduction(eq("C001"), any(), eq("emp7"));
        verify(store).hist("C001", 1L, "DEDUCTION", 30L, "UPDATE", before.toString(), after.toString(), null, "emp7");
    }

    @Test void 기준판_한도를_넘으면_경고하고_한도가_없으면_확인불가_경고() {
        when(rates.won("YE_INSURANCE_CREDIT_MAX_WON", 2026)).thenReturn(1_000_000L);
        List<Deduction> deds = List.of(ded(1, "INSURANCE", "GENERAL", null, "가짜A", 700_000, null),
                ded(2, "INSURANCE", "GENERAL", null, "가짜B", 400_000, null));
        assertThat(service.checks("C001", T, List.of(), deds, List.of(), true))
                .filteredOn(x -> x.code().equals("LIMIT_OVER")).singleElement()
                .satisfies(x -> assertThat(x.message()).contains("1,100,000").contains("1,000,000"));
        List<Deduction> atLimit = List.of(ded(1, "INSURANCE", "GENERAL", null, "가짜A", 1_000_000, null));
        assertThat(service.checks("C001", T, List.of(), atLimit, List.of(), true))
                .noneMatch(x -> x.code().equals("LIMIT_OVER"));
        when(rates.won("YE_RENT_CREDIT_MAX_WON", 2026)).thenThrow(new IllegalStateException("기준판 없음"));
        List<Deduction> rent = List.of(ded(3, "HOUSING", "RENT", null, "가짜임대인", 1, null));
        assertThat(service.checks("C001", T, List.of(), rent, List.of(), true))
                .extracting(Warning::code).containsExactly("LIMIT_UNAVAILABLE");
    }

    @Test void 교육비_한도는_대상자별로_본다() {
        when(rates.won("YE_EDUCATION_CREDIT_SCHOOL_MAX_WON", 2026)).thenReturn(3_000_000L);
        List<Dependent> deps = List.of(new Dependent(4, 1, "LINEAL_DESC", "가짜첫째", JAN, true, false, false, false,
                "MANUAL"), new Dependent(5, 1, "LINEAL_DESC", "가짜둘째", JAN, true, false, false, false, "MANUAL"));
        List<Deduction> deds = List.of(ded(1, "EDUCATION", "SCHOOL", 4L, "가짜학교", 2_000_000, null),
                ded(2, "EDUCATION", "SCHOOL", 5L, "가짜학교2", 2_000_000, null),
                ded(3, "EDUCATION", "SCHOOL", 4L, "가짜학원", 1_500_000, null));
        assertThat(service.checks("C001", T, deps, deds, List.of(), true))
                .filteredOn(x -> x.code().equals("LIMIT_OVER")).singleElement()
                .satisfies(x -> {
                    assertThat(x.message()).startsWith("가짜첫째");
                    assertThat(x.refId()).isEqualTo(4L);
                });
    }
}
