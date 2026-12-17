package com.glassehr.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.contract.ContractDtos.ContractView;
import com.glassehr.contract.ContractDtos.DeliveryRequest;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 근로계약 가져오기(#207)의 정상·오류 사례. 사번·금액은 모두 명백한 가짜 값이다.
 */
class ContractImportTargetTest {

    private static final String HEADER = new String(ImportCsv.template(ContractImportTarget.COLUMNS),
            StandardCharsets.UTF_8).replace("﻿", "").lines().findFirst().orElseThrow();
    private static final RequestActor ACTOR = new RequestActor("hr1", RequestActor.Role.HR, "127.0.0.1", "C001");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    private ContractService contracts;
    private JdbcTemplate jdbc;
    private ContractImportTarget target;
    private DataImportService svc;

    @BeforeEach
    void setUp() {
        contracts = mock(ContractService.class);
        jdbc = mock(JdbcTemplate.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(anyString(), anyString())).thenReturn(List.of());
        List<CommonCode> types = List.of(code("REGULAR", "정규직"), code("CONTRACT", "기간제"));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.EMPLOYMENT_TYPE))
                .thenReturn(types);
        when(employees.findByEnterCdAndEmpNo(anyString(), anyString())).thenReturn(Optional.empty());
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(1L);
        when(e.getEmpNo()).thenReturn("X0001");
        when(employees.findByEnterCdAndEmpNo("C001", "X0001")).thenReturn(Optional.of(e));
        target = new ContractImportTarget(contracts, employees, codes,
                Validation.buildDefaultValidatorFactory().getValidator(), jdbc,
                Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), ZoneId.of("Asia/Seoul")));
        svc = new DataImportService(mock(ImportBatchStore.class));
    }

    private static CommonCode code(String code, String name) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.isActive()).thenReturn(true);
        return c;
    }

    /**
     * 양식 열 순서: 사번,계약유형,계약체결일,계약시작일,계약종료일,임금액,임금지급단위,1주소정근로시간(분),
     * 임금구성항목~그밖의근로조건(10칸),서면교부일
     */
    private static String row(String empNo, String type, String signed, String start, String end, String wage,
            String unit, String delivered) {
        return String.join(",", empNo, type, signed, start, end, wage, unit, "2400", "", "", "", "", "", "", "", "",
                "", "", delivered);
    }

    private static byte[] file(String... rows) {
        return ("﻿" + HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static ContractView view(long id, LocalDate start) {
        ContractView v = mock(ContractView.class);
        when(v.contractId()).thenReturn(id);
        when(v.startDate()).thenReturn(start);
        return v;
    }

    @Test
    void 기간제에서_정규직으로_이어진_계약을_순서대로_등록하고_교부일을_기록한다() {
        // 결과 mock 은 when(...) 밖에서 먼저 만든다(안에서 만들면 Mockito UnfinishedStubbing).
        ContractView first = view(11L, LocalDate.of(2020, 3, 2));
        ContractView second = view(12L, LocalDate.of(2021, 3, 2));
        when(contracts.createImport(eq("C001"), eq(1L), any(), any())).thenReturn(first, second);
        byte[] f = file(row("X0001", "기간제", "2020-02-20", "2020-03-02", "2021-03-01", "\"2,500,000\"", "월급", ""),
                row("X0001", "REGULAR", "2021-02-25", "2021-03-02", "", "\"3,000,000\"", "MONTHLY", "2021-02-25"));

        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        Confirmed c = svc.confirm(target, "C001", f, "contract.csv", ACTOR);
        assertThat(c.labels()).containsExactly("X0001 2020-03-02", "X0001 2021-03-02");
        verify(contracts).createImport(eq("C001"), eq(1L), argThat(r -> "CONTRACT".equals(r.contractTypeCode())
                && Long.valueOf(2_500_000L).equals(r.wageAmount()) && "MONTHLY".equals(r.wageUnitCode())
                && Integer.valueOf(2400).equals(r.weeklyContractMinutes())
                && LocalDate.of(2021, 3, 1).equals(r.endDate())), any());
        verify(contracts).createImport(eq("C001"), eq(1L), argThat(r -> "REGULAR".equals(r.contractTypeCode())
                && Long.valueOf(3_000_000L).equals(r.wageAmount()) && r.endDate() == null), any());
        // 교부일은 둘째 계약만 기록한다.
        verify(contracts, times(1)).recordDelivery(anyString(), anyLong(), any());
        verify(contracts).recordDelivery("C001", 12L, new DeliveryRequest(LocalDate.of(2021, 2, 25)));
    }

    @Test
    void 행별_오류_사례() {
        Preview p = svc.preview(target, "C001", file(
                row("X9999", "REGULAR", "2020-02-20", "2020-03-02", "", "", "", ""),                    // 없는 사번
                row("X0001", "REGULAR", "2020-02-20", "2020-03-02", "", "2500000.5", "월급", ""),       // 소수 금액
                row("X0001", "REGULAR", "2020-02-20", "2020-03-02", "", "", "", "2020-02-19"),          // 교부일 < 체결일
                row("X0001", "REGULAR", "2020-02-20", "2020-03-02", "", "", "", "2026-12-06"),          // 교부일 미래
                row("X0001", "NOPE", "2020-02-20", "2020-03-02", "", "", "", ""),                       // 없는 고용형태
                row("X0001", "REGULAR", "2020-02-20", "2020-03-02", "", "", "격주급", "")));             // 없는 지급단위
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(6);
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("없는 사번"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("원 단위 정수"));
        assertThat(p.rows().get(2).errors()).anyMatch(s -> s.contains("체결일 이후"));
        assertThat(p.rows().get(3).errors()).anyMatch(s -> s.contains("오늘 이후"));
        assertThat(p.rows().get(4).errors()).anyMatch(s -> s.contains("없는 고용형태"));
        assertThat(p.rows().get(5).errors()).isNotEmpty();
    }

    @Test
    void 같은_파일_안에서_기간이_겹치거나_시작일이_거꾸로면_오류다() {
        Preview overlap = svc.preview(target, "C001", file(
                row("X0001", "CONTRACT", "2020-02-20", "2020-03-02", "2021-03-01", "", "", ""),
                row("X0001", "CONTRACT", "2021-02-20", "2021-03-01", "2022-02-28", "", "", "")));
        assertThat(overlap.rows().get(1).errors()).anyMatch(s -> s.contains("앞 계약(2020-03-02 ~ 2021-03-01)과 기간이 겹쳐요"));

        Preview reversed = svc.preview(target, "C001", file(
                row("X0001", "CONTRACT", "2021-02-20", "2021-03-02", "2022-03-01", "", "", ""),
                row("X0001", "CONTRACT", "2020-02-20", "2020-03-02", "2021-03-01", "", "", "")));
        assertThat(reversed.rows().get(1).errors()).anyMatch(s -> s.contains("시작일 순서로"));
    }

    @Test
    void 이미_있는_계약과_겹치는_등_계약_등록_규칙_위반은_그_행_오류다() {
        doThrow(new ContractException(HttpStatus.CONFLICT, "2019-01-01부터의 계약과 기간이 겹쳐요"))
                .when(contracts).checkImport(eq("C001"), eq(1L), any());
        Preview p = svc.preview(target, "C001", file(
                row("X0001", "REGULAR", "2020-02-20", "2020-03-02", "", "", "", "")));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.rows().get(0).errors()).containsExactly("2019-01-01부터의 계약과 기간이 겹쳐요");
    }

    @Test
    void 가져온_계약은_되돌리면_지운다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM employment_contract"), eq(Long.class), eq("C001"),
                eq(11L))).thenReturn(List.of(1L));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM employment_contract"), eq(Integer.class),
                eq("C001"), eq(1L), eq(11L))).thenReturn(0);
        target.undo("C001", 11L, "X0001 2020-03-02", ACTOR);
        verify(jdbc).update("DELETE FROM employment_contract WHERE enter_cd = ? AND contract_id = ?", "C001", 11L);
    }

    @Test
    void 가져온_뒤_새_계약이_등록됐으면_되돌리지_않는다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM employment_contract"), eq(Long.class), eq("C001"),
                eq(11L))).thenReturn(List.of(1L));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM employment_contract"), eq(Integer.class),
                eq("C001"), eq(1L), eq(11L))).thenReturn(1);
        assertThatThrownBy(() -> target.undo("C001", 11L, "X0001 2020-03-02", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(jdbc, never()).update(startsWith("DELETE"), any(Object[].class));
    }
}
