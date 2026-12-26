package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 사번 형식·순번 규칙(#9). 동시 등록 시 잠금 동작은 EmployeeOracleTest 에서 본다. */
class EmpNoGeneratorTest {

    private static final String E = "C001";

    private final Map<String, BizSite> siteStore = new HashMap<>();
    private final Map<String, EmpNoSeq> seqStore = new HashMap<>();
    private EmpNoGenerator gen;

    @BeforeEach
    void setUp() {
        BizSiteRepository sites = mock(BizSiteRepository.class);
        when(sites.findForUpdate(eq(E), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(siteStore.get(inv.<String>getArgument(1))));
        EmpNoSeqRepository seqs = mock(EmpNoSeqRepository.class);
        when(seqs.findForUpdate(eq(E), anyString(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(seqStore.get(inv.getArgument(1) + "/" + inv.getArgument(2))));
        when(seqs.saveAndFlush(any())).thenAnswer(inv -> {
            EmpNoSeq s = inv.getArgument(0);
            seqStore.put(s.getSiteCode() + "/" + s.getHireYear(), s);
            return s;
        });
        siteStore.put("S01", new BizSite(E, "S01", "예시", true));
        siteStore.put("S02", new BizSite(E, "S02", "예시2", true));
        siteStore.put("S09", new BizSite(E, "S09", "중지", false));
        gen = new EmpNoGenerator(sites, seqs);
    }

    @Test
    void 사업장_입사연도별로_001부터_차례로() {
        assertThat(gen.next(E, "S01", LocalDate.of(2026, 1, 2))).isEqualTo("S01-2026-001");
        assertThat(gen.next(E, "S01", LocalDate.of(2026, 12, 31))).isEqualTo("S01-2026-002");
        assertThat(gen.next(E, "S01", LocalDate.of(2027, 1, 1))).isEqualTo("S01-2027-001");
        assertThat(gen.next(E, "S02", LocalDate.of(2026, 5, 1))).isEqualTo("S02-2026-001");
        assertThat(gen.next(E, "S01", LocalDate.of(2026, 6, 1))).isEqualTo("S01-2026-003");
    }

    @Test
    void 사번은_DB_CHECK과_같은_형식이고_12자다() {
        String no = gen.next(E, "S01", LocalDate.of(2026, 1, 2));
        assertThat(no).matches(EmpNoGenerator.EMP_NO_PATTERN).hasSize(12);
        assertThat(EmpNoGenerator.format("S01", 2026, 7)).isEqualTo("S01-2026-007");
    }

    @Test
    void 순번이_999를_넘으면_거부한다() {
        seqStore.put("S01/2026", new EmpNoSeq(E, "S01", 2026, 998));
        assertThat(gen.next(E, "S01", LocalDate.of(2026, 1, 2))).isEqualTo("S01-2026-999");
        assertThatThrownBy(() -> gen.next(E, "S01", LocalDate.of(2026, 1, 2)))
                .isInstanceOfSatisfying(EmployeeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 없는_사업장과_사용중지_사업장은_거부한다() {
        assertThatThrownBy(() -> gen.next(E, "S05", LocalDate.of(2026, 1, 2))).isInstanceOf(EmployeeException.class);
        assertThatThrownBy(() -> gen.next(E, "S09", LocalDate.of(2026, 1, 2))).isInstanceOf(EmployeeException.class);
        assertThat(seqStore).isEmpty();
    }

    // ───── 법인별 사번 규칙(V143) ─────

    private final Map<String, Employee> existing = new HashMap<>();

    private final BizSiteRepository ruleSites = mock(BizSiteRepository.class);
    private final EmpNoRules rules = mock(EmpNoRules.class);

    private EmpNoGenerator withRule(EmpNoRule rule) {
        when(ruleSites.findForUpdate(eq(E), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(siteStore.get(inv.<String>getArgument(1))));
        EmpNoSeqRepository seqs = mock(EmpNoSeqRepository.class);
        when(seqs.findForUpdate(eq(E), anyString(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(seqStore.get(inv.getArgument(1) + "/" + inv.getArgument(2))));
        when(seqs.saveAndFlush(any())).thenAnswer(inv -> {
            EmpNoSeq s = inv.getArgument(0);
            seqStore.put(s.getSiteCode() + "/" + s.getHireYear(), s);
            return s;
        });
        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(employees.findByEnterCdAndEmpNo(eq(E), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(existing.get(inv.<String>getArgument(1))));
        when(rules.find(E)).thenReturn(rule);
        return new EmpNoGenerator(ruleSites, seqs, rules, employees);
    }

    @Test
    void 연도와_순번만_있는_규칙은_사업장이_달라도_법인에서_하나로_센다() {
        EmpNoGenerator g = withRule(new EmpNoRule("{YYYY}{SEQ}", 3));
        assertThat(g.next(E, "S01", LocalDate.of(2025, 3, 2))).isEqualTo("2025001");
        assertThat(g.next(E, "S02", LocalDate.of(2025, 7, 1))).isEqualTo("2025002");
        assertThat(g.next(E, "S01", LocalDate.of(2026, 1, 2))).isEqualTo("2026001");
        var locks = inOrder(rules, ruleSites);
        locks.verify(rules).lockEnter(E);
        locks.verify(ruleSites).findForUpdate(E, "S01");
        locks.verify(rules).lockEnter(E);
        locks.verify(ruleSites).findForUpdate(E, "S02");
        assertThat(seqStore).containsKeys("*/2025", "*/2026");
    }

    @Test
    void 영문_접두와_두자리_연도_순번만_있는_규칙() {
        assertThat(withRule(new EmpNoRule("HR{YY}-{SEQ}", 4)).next(E, "S01", LocalDate.of(2026, 1, 2))).isEqualTo("HR26-0001");
        seqStore.clear();
        EmpNoGenerator g = withRule(new EmpNoRule("E{SEQ}", 5));
        assertThat(g.next(E, "S01", LocalDate.of(2020, 1, 2))).isEqualTo("E00001");
        assertThat(g.next(E, "S02", LocalDate.of(2026, 1, 2))).isEqualTo("E00002");
        assertThat(seqStore).containsKey("*/0");
    }

    @Test
    void 이미_있는_사번과_겹치면_다음_순번으로_건너뛰고_자릿수를_넘으면_거부한다() {
        existing.put("20251", mock(Employee.class));
        existing.put("20252", mock(Employee.class));
        EmpNoGenerator g = withRule(new EmpNoRule("{YYYY}{SEQ}", 1));
        assertThat(g.next(E, "S01", LocalDate.of(2025, 1, 2))).isEqualTo("20253");
        seqStore.put("*/2025", new EmpNoSeq(E, "*", 2025, 9));
        assertThatThrownBy(() -> g.next(E, "S01", LocalDate.of(2025, 1, 2)))
                .isInstanceOfSatisfying(EmployeeException.class, e -> assertThat(e.getMessage()).contains("자릿수를 늘려"));
    }

    @Test
    void 규칙_검사() {
        assertThat(EmpNoRule.problems("{SITE}-{YYYY}-{SEQ}", 3)).isEmpty();
        assertThat(EmpNoRule.problems("{YYYY}{SEQ}", 3)).isEmpty();
        assertThat(EmpNoRule.problems("{YYYY}", 3)).singleElement().asString().contains("{SEQ}");
        assertThat(EmpNoRule.problems("{SEQ}{SEQ}", 3)).isNotEmpty();
        assertThat(EmpNoRule.problems("A/{SEQ}", 3)).singleElement().asString().contains("'/'");
        assertThat(EmpNoRule.problems("-{SEQ}", 3)).singleElement().asString().contains("영문이나 숫자로 시작");
        assertThat(EmpNoRule.problems("ABCDEFGHIJKLMN{YYYY}{SEQ}", 3)).singleElement().asString().contains("20자");
        assertThat(EmpNoRule.problems("{SEQ}", 7)).isNotEmpty();
        assertThat(EmpNoRule.problems("{SEQ}", 1)).singleElement().asString().contains("2자 이상");
        assertThat(new EmpNoRule("{YYYY}{SEQ}", 3).format("S01", 2025, 3)).isEqualTo("2025003").matches(EmpNoRule.EMP_NO_PATTERN);
    }
}
