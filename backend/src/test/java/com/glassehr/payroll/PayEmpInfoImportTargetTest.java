package com.glassehr.payroll;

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

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.employee.RequestActor;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 사원 급여 정보 엑셀 가져오기(#415): 정상 행 저장(계좌 암호화 포함)과 행별 오류. 금액·계좌번호는 가짜 값. */
class PayEmpInfoImportTargetTest {

    private static final String ENTER = "C001";
    private static final RequestActor ACTOR = new RequestActor("pay1", RequestActor.Role.HR, "127.0.0.1", ENTER);
    private static final String HEADER = "사번,적용시작일,임금형태,임금금액,공제대상가족수,자녀수,원천징수비율,은행,계좌번호,예금주";
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);

    private PayEmpInfoStore store;
    private PayEmpInfoImportTarget target;
    private final DataImportService svc = new DataImportService(mock(ImportBatchStore.class));

    @BeforeEach
    void setUp() {
        store = mock(PayEmpInfoStore.class);
        PayEmpInfoService info = new PayEmpInfoService(store, mock(PayItemStore.class));
        TenantRrnKeys keys = mock(TenantRrnKeys.class);
        byte[] dek = new byte[32];
        Arrays.fill(dek, (byte) 3);
        when(keys.tenantOf(ENTER)).thenReturn("T1");
        when(keys.current("T1")).thenReturn(new TenantRrnKeys.DataKey("T1", 1, dek, dek));
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) 1);
        String b64 = Base64.getEncoder().encodeToString(k);
        Arrays.fill(k, (byte) 9);
        String hmac = Base64.getEncoder().encodeToString(k);
        PayEmpAccountService accounts = new PayEmpAccountService(store, info, keys,
                new RrnCrypto("1:" + b64, "1", hmac));
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(anyString(), anyString())).thenReturn(List.of());
        CommonCode bank = mock(CommonCode.class);
        when(bank.getCode()).thenReturn("BANK_A");
        when(bank.getCodeName()).thenReturn("가짜은행");
        when(bank.isActive()).thenReturn(true);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(ENTER, CodeGroups.PAY_BANK))
                .thenReturn(List.of(bank));
        target = new PayEmpInfoImportTarget(store, info, accounts, codes);

        when(store.empIdByNo(ENTER, "X0001")).thenReturn(Optional.of(1L));
        when(store.empIdByNo(ENTER, "X0002")).thenReturn(Optional.of(2L));
        when(store.empIdByNo(ENTER, "NOPE")).thenReturn(Optional.empty());
        for (long id = 1; id <= 2; id++) {
            when(store.employee(ENTER, id)).thenReturn(Optional.of(new Emp(id, "X000" + id, "예시사원0" + id, JAN, null)));
        }
        when(store.bankExists(ENTER, "BANK_A")).thenReturn(true);
        when(store.insertWage(eq(ENTER), any(), eq("pay1"))).thenReturn(11L);
        when(store.wage(ENTER, 11L)).thenReturn(Optional.of(new Wage(11L, 1L, "ANNUAL", 1, JAN, null, null, null)));
        when(store.insertTaxFamily(eq(ENTER), any(), eq("pay1"))).thenReturn(21L);
        when(store.taxFamily(ENTER, 21L)).thenReturn(Optional.of(new TaxFamily(21L, 1L, 2, 1, null, JAN, null)));
        when(store.insertAccount(eq(ENTER), any(), any(), eq(1), eq("pay1"))).thenReturn(31L);
        when(store.account(ENTER, 31L))
                .thenReturn(Optional.of(new Account(31L, 2L, "BANK_A", "*******2222", "예시사원02", JAN, null)));
    }

    private static byte[] csv(String... rows) {
        return ("﻿" + HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 정상_행은_채운_묶음만_그_날짜부터_새_이력으로_넣는다() {
        byte[] f = csv("X0001,2026-01-01,annual,1,2,1,,,,",
                "X0002,2026-01-01,,,,,,가짜은행,000-1111-2222,예시사원02");
        Preview p = svc.preview(target, ENTER, f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        // 금액·계좌번호 열은 미리보기에 보이지 않는다.
        assertThat(p.rows().toString()).doesNotContain("000-1111-2222");

        Confirmed c = svc.confirm(target, ENTER, f, "pay.csv", ACTOR);
        assertThat(c.labels()).containsExactly("X0001 2026-01-01", "X0002 2026-01-01");
        ArgumentCaptor<Wage> w = ArgumentCaptor.forClass(Wage.class);
        verify(store).insertWage(eq(ENTER), w.capture(), eq("pay1"));
        assertThat(w.getValue().wageType()).isEqualTo("ANNUAL");
        assertThat(w.getValue().effectiveFrom()).isEqualTo(JAN);
        verify(store).insertTaxFamily(eq(ENTER), any(), eq("pay1"));
        ArgumentCaptor<byte[]> sealed = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<Account> a = ArgumentCaptor.forClass(Account.class);
        verify(store).insertAccount(eq(ENTER), a.capture(), sealed.capture(), eq(1), eq("pay1"));
        assertThat(a.getValue().bankCode()).isEqualTo("BANK_A");
        assertThat(a.getValue().accountNoMasked()).isEqualTo("*******2222");
        assertThat(new String(sealed.getValue(), StandardCharsets.ISO_8859_1)).doesNotContain("00011112222");
        verify(store, org.mockito.Mockito.atLeastOnce()).lockEmployee(ENTER, 1L);
    }

    @Test
    void 행별_오류_사례() {
        when(store.wages(ENTER, 2L)).thenReturn(List.of(new Wage(5L, 2L, "MONTHLY", 1, JAN, null, null, null)));
        Preview p = svc.preview(target, ENTER, csv(
                "NOPE,2026-01-01,ANNUAL,1,,,,,,",                  // 없는 사번
                "X0001,2026-01-01,ANNUAL,,,,,,,",                  // 금액 빠짐
                "X0001,2026-01-01,,,,,,모르는은행,000-1,예시사원01", // 없는 은행
                "X0002,2025-12-01,MONTHLY,1,,,,,,",                // 기존 임금(뒤에 시작)과 겹침 — 앞 이력이 아니라 닫을 수 없음
                "X0001,,ANNUAL,1,,,,,,",                           // 적용시작일 빠짐
                "X0001,2026-01-01,,,,,,,,"));                      // 채운 묶음 없음
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(6);
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("없는 사번이에요: NOPE"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("임금형태와 임금금액은 함께"));
        assertThat(p.rows().get(2).errors()).anyMatch(s -> s.contains("은행"));
        assertThat(p.rows().get(3).errors()).anyMatch(s -> s.contains("겹쳐요"));
        assertThat(p.rows().get(4).errors()).anyMatch(s -> s.contains("적용시작일"));
        assertThat(p.rows().get(5).errors()).anyMatch(s -> s.contains("하나 이상"));
        // 오류 문구에 계좌번호를 넣지 않는다.
        assertThat(p.rows().get(2).errors().toString()).doesNotContain("000-1");
        verify(store, never()).insertWage(anyString(), any(), anyString());
    }

    @Test
    void 같은_사번이_파일에_두_번이면_오류() {
        Preview p = svc.preview(target, ENTER, csv("X0001,2026-01-01,ANNUAL,1,,,,,,",
                "X0001,2026-07-01,ANNUAL,1,,,,,,"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("두 번"));
    }

    @Test
    void 되돌리기는_하지_않는다() {
        assertThatThrownBy(() -> target.undo(ENTER, 11L, "X0001 2026-01-01", ACTOR))
                .isInstanceOf(DataImportException.class);
        verify(store, never()).delete(anyString(), any(), org.mockito.ArgumentMatchers.anyLong());
        verify(store, never()).insertAccount(anyString(), any(), any(), anyInt(), anyString());
    }
}
