package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.DataImportService.RowResult;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.YearEndSettlementStore.Employment;
import com.glassehr.payroll.YearEndSettlementStore.PrevWork;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** #563 종(전)근무지 일괄 등록: 법인 소속·귀속연도·현 근무지 사업자번호 구별·중복·합계 검사와 오류 행 처리. */
class YePrevWorkImportTargetTest {
    static final String HEADER = "사번,귀속연도,근무처명,사업자등록번호,근무시작일,근무종료일,증빙번호,지급총액,과세급여,비과세급여,"
            + "결정세액_소득세,결정세액_지방소득세,국민연금근로자분,건강보험근로자분,장기요양보험근로자분,고용보험근로자분\n";

    YearEndSettlementStore store = mock(YearEndSettlementStore.class);
    YePrevWorkImportTarget target = new YePrevWorkImportTarget(store);
    DataImportService imports = new DataImportService(mock(ImportBatchStore.class));

    @BeforeEach void setUp() {
        when(store.ownBizNos("C001")).thenReturn(List.of("1112233333"));
        when(store.employmentByNo("C001", "E1")).thenReturn(Optional.of(
                new Employment(7, "E1", "가짜일", LocalDate.of(2026, 4, 1), null)));
        when(store.employmentByNo("C001", "OLD")).thenReturn(Optional.of(
                new Employment(8, "OLD", "가짜이", LocalDate.of(2020, 1, 1), LocalDate.of(2025, 12, 31))));
        when(store.employmentByNo(eq("C001"), eq("NONE"))).thenReturn(Optional.empty());
    }

    private Preview preview(String rows) {
        return imports.preview(target, "C001", (HEADER + rows).getBytes(StandardCharsets.UTF_8));
    }

    private static String row(String empNo, String biz, String from, String to, String ev, long total, long tax,
            long non) {
        return empNo + ",2026,가나상사," + biz + "," + from + "," + to + "," + ev + "," + total + "," + tax + "," + non
                + ",100,10,0,0,0,0\n";
    }

    @Test void 올바른_행은_통과하고_현_근무지와_겹치면_경고만() {
        Preview p = preview(row("E1", "999-88-77777", "2026-01-01", "2026-03-31", "EV1", 3_000_000, 2_800_000, 200_000)
                + row("E1", "9998877778", "2026-02-01", "2026-04-30", "EV2", 100, 100, 0));
        assertThat(p.confirmable()).isTrue();
        assertThat(p.errorRows()).isZero();
        assertThat(p.rows().get(0).warnings()).isEmpty();
        assertThat(p.rows().get(1).warnings()).anyMatch(w -> w.contains("겹쳐요"));
    }

    @Test void 오류_행은_사유를_보여_주고_확정할_수_없다() {
        when(store.prevWorkExists("C001", 2026, 7L, "9998877777", "DUP")).thenReturn(true);
        Preview p = preview(
                row("E1", "1112233333", "2026-01-01", "2026-03-31", "EV1", 100, 100, 0)       // 이 법인 사업자번호
                + row("E1", "9998877777", "2026-01-01", "2026-03-31", "EV2", 100, 90, 0)      // 합계 불일치
                + row("E1", "9998877777", "2025-12-01", "2026-03-31", "EV3", 100, 100, 0)     // 귀속연도 밖
                + row("E1", "9998877777", "2026-01-01", "2026-03-31", "DUP", 100, 100, 0)     // 이미 등록
                + row("NONE", "9998877777", "2026-01-01", "2026-03-31", "EV4", 100, 100, 0)   // 없는 사번
                + row("OLD", "9998877777", "2026-01-01", "2026-03-31", "EV5", 100, 100, 0)    // 2026 재직 아님
                + row("E1", "12345", "2026-01-01", "2026-03-31", "EV6", 100, 100, 0)          // 사업자번호 형식
                + row("E1", "9998877777", "2026-01-01", "2026-03-31", "EV7", 100, 100, 0)
                + row("E1", "999-88-77777", "2026-01-01", "2026-03-31", "EV7", 100, 100, 0)   // 파일 안 중복
                + "E1,2026,가나상사,9998877777,2026-01-01,2026-03-31,EV8,,,,,,,,,\n");        // 금액 누락
        assertThat(p.confirmable()).isFalse();
        List<RowResult> r = p.rows();
        assertThat(r.get(0).errors()).anyMatch(e -> e.contains("기초 데이터"));
        assertThat(r.get(1).errors()).anyMatch(e -> e.contains("지급총액"));
        assertThat(r.get(2).errors()).anyMatch(e -> e.contains("귀속연도"));
        assertThat(r.get(3).errors()).anyMatch(e -> e.contains("이미 등록"));
        assertThat(r.get(4).errors()).anyMatch(e -> e.contains("없는 사번"));
        assertThat(r.get(5).errors()).anyMatch(e -> e.contains("재직하지"));
        assertThat(r.get(6).errors()).anyMatch(e -> e.contains("10자리"));
        assertThat(r.get(7).errors()).isEmpty();
        assertThat(r.get(8).errors()).anyMatch(e -> e.contains("두 번"));
        assertThat(r.get(9).errors()).anyMatch(e -> e.contains("과세급여"));
        assertThat(p.errorRows()).isEqualTo(9);
        // 금액은 미리보기 값에 나오지 않는다.
        assertThat(r.get(7).values()).doesNotContainKeys("지급총액", "과세급여", "결정세액_소득세");
    }

    @Test void 필수_열이_없으면_파일_오류() {
        Preview p = imports.preview(target, "C001", "사번,귀속연도\nE1,2026\n".getBytes(StandardCharsets.UTF_8));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.fileErrors()).anyMatch(e -> e.contains("필수 열"));
    }

    @Test void 저장할_때_다시_중복과_마감_단계를_본다() {
        PrevWork w = new PrevWork(0, 2026, 7, "E1", "가짜일", "가나상사", "9998877777", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 3, 31), "EV1", 100, 100, 0, 10, 1, 0, 0, 0, 0, "IMPORT");
        RequestActor actor = new RequestActor("payclose1", RequestActor.Role.ADMIN, "127.0.0.1", "C001");
        when(store.prevWorkExists("C001", 2026, 7L, "9998877777", "EV1")).thenReturn(true);
        assertThatThrownBy(() -> target.apply("C001", w, actor)).isInstanceOf(DataImportException.class);
        when(store.prevWorkExists("C001", 2026, 7L, "9998877777", "EV1")).thenReturn(false);
        when(store.targetOf("C001", 2026, 7L)).thenReturn(Optional.of(new Target(1, 2026, 7, "E1", "가짜일",
                "CONTINUING", LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 31), "MGR_CLOSED", false, null)));
        assertThatThrownBy(() -> target.apply("C001", w, actor)).isInstanceOf(DataImportException.class);
        verify(store, never()).insertPrevWork(anyString(), any(), anyString());
        when(store.targetOf("C001", 2026, 7L)).thenReturn(Optional.empty());
        when(store.insertPrevWork("C001", w, "payclose1")).thenReturn(55L);
        assertThat(target.apply("C001", w, actor).refId()).isEqualTo(55L);
    }

    @Test void 되돌리기는_담당자_마감_이후면_막는다() {
        PrevWork w = new PrevWork(9, 2026, 7, "E1", "가짜일", "가나상사", "9998877777", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 3, 31), "EV1", 100, 100, 0, 10, 1, 0, 0, 0, 0, "IMPORT");
        when(store.prevWork("C001", 9L)).thenReturn(Optional.of(w));
        when(store.targetOf(eq("C001"), anyInt(), anyLong())).thenReturn(Optional.of(new Target(1, 2026, 7, "E1",
                "가짜일", "CONTINUING", LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 31), "CONFIRMED", false, null)));
        assertThatThrownBy(() -> target.undo("C001", 9L, "x", null)).isInstanceOf(DataImportException.class);
        verify(store, never()).deletePrevWork(anyString(), anyLong());
    }
}
