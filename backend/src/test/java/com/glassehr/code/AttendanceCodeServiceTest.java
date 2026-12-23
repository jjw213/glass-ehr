package com.glassehr.code;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.code.AttendanceCodeDtos.AttendanceCodeCreateRequest;
import com.glassehr.code.AttendanceCodeDtos.AttendanceCodeUpdateRequest;
import com.glassehr.code.AttendanceCodeDtos.AttendanceCodeView;
import com.glassehr.code.AttendanceCodeDtos.LeaveDetailRequest;
import com.glassehr.code.AttendanceCodeDtos.LegalValue;
import com.glassehr.code.AttendanceCodeDtos.WorkDetailRequest;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AttendanceCodeServiceTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 25, 9, 0);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    private static final String E = "C001";
    private static final String LEAVE = CodeGroups.LEAVE_TYPE;

    private CodeGroupRepository groups;
    private CommonCodeRepository codes;
    private CodeUsageRepository usages;
    private AttendanceLeaveTypeRepository leaves;
    private AttendanceTypeDetailRepository works;
    private LegalRateService legalRates;
    private AttendanceCodeService service;

    @BeforeEach
    void setUp() {
        groups = mock(CodeGroupRepository.class);
        codes = mock(CommonCodeRepository.class);
        usages = mock(CodeUsageRepository.class);
        leaves = mock(AttendanceLeaveTypeRepository.class);
        legalRates = mock(LegalRateService.class);
        // UTC 00:00 = 서울 09:00
        Clock clock = Clock.fixed(Instant.parse("2026-11-25T00:00:00Z"), ZoneId.of("UTC"));
        CommonCodeService common = new CommonCodeService(groups, codes, usages,
                new AppointmentTypeRules(mock(AppointmentTypeRuleRepository.class), codes), clock);
        works = mock(AttendanceTypeDetailRepository.class);
        service = new AttendanceCodeService(common, codes, leaves, works, legalRates, clock);
        when(codes.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(leaves.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(works.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        for (String g : CodeGroups.ATTENDANCE) {
            CodeGroup group = new CodeGroup(E, g, g, null, 0, true, true, T0).withEditPage("attendanceCodes");
            when(groups.findByEnterCdAndGroupCode(E, g)).thenReturn(Optional.of(group));
            when(groups.existsByEnterCdAndGroupCode(E, g)).thenReturn(true);
        }
        when(legalRates.findEffective(anyString(), any())).thenReturn(Optional.empty());
    }

    private static LeaveDetailRequest dayOnly(boolean paid, String limit) {
        return new LeaveDetailRequest(true, false, false, paid, false, limit == null ? null : new BigDecimal(limit));
    }

    private static AttendanceCodeCreateRequest refresh() {
        return new AttendanceCodeCreateRequest("REFRESH", "리프레시 휴가", null, 140, true, "COMPANY",
                dayOnly(true, "5"));
    }

    private static CommonCode stored(String code, String processType, boolean system) {
        CommonCode c = new CommonCode(E, LEAVE, code, code + "명", null, 10, true, processType, T0);
        return system ? c.markSystem() : c;
    }

    private static AttendanceLeaveType detail(String code, Boolean paid, String limit) {
        AttendanceLeaveType d = new AttendanceLeaveType(E, code, T0);
        d.change(true, false, false, paid, false, limit == null ? null : new BigDecimal(limit), T0);
        return d;
    }

    @Test
    void 약정휴가_리프레시_휴가를_추가한다() {
        AttendanceCodeView v = service.create(E, LEAVE, refresh());

        assertThat(v.code()).isEqualTo("REFRESH");
        assertThat(v.processType()).isEqualTo("COMPANY");
        assertThat(v.system()).isFalse();
        assertThat(v.leave().paid()).isTrue();
        assertThat(v.leave().unitDay()).isTrue();
        assertThat(v.leave().unitHalfDay()).isFalse();
        assertThat(v.leave().annualLimitDays()).isEqualByComparingTo("5");
        assertThat(v.leave().legalValues()).isEmpty();
        verify(leaves).saveAndFlush(any());
    }

    @Test
    void 같은_코드값이면_409() {
        when(codes.existsByEnterCdAndGroupCodeAndCode(E, LEAVE, "REFRESH")).thenReturn(true);
        assertThatThrownBy(() -> service.create(E, LEAVE, refresh()))
                .isInstanceOfSatisfying(CodeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 법정휴가_처리방식으로는_추가할_수_없다() {
        var req = new AttendanceCodeCreateRequest("X", "x", null, 1, true, "STATUTORY", dayOnly(true, null));
        assertThatThrownBy(() -> service.create(E, LEAVE, req))
                .isInstanceOfSatisfying(CodeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(codes, never()).saveAndFlush(any());
    }

    @Test
    void 무급휴가는_유급일_수_없고_사용_단위가_하나는_있어야_한다() {
        var unpaidPaid = new AttendanceCodeCreateRequest("X", "x", null, 1, true, "UNPAID", dayOnly(true, null));
        var noUnit = new AttendanceCodeCreateRequest("Y", "y", null, 1, true, "COMPANY",
                new LeaveDetailRequest(false, false, false, true, false, null));
        var noDetail = new AttendanceCodeCreateRequest("Z", "z", null, 1, true, "COMPANY", null);
        for (var req : List.of(unpaidPaid, noUnit, noDetail)) {
            assertThatThrownBy(() -> service.create(E, LEAVE, req)).isInstanceOf(CodeException.class);
        }
    }

    private static WorkDetailRequest work(String recognition, boolean day, boolean half, boolean hour, boolean exempt) {
        return new WorkDetailRequest(recognition, day, half, hour, exempt, true, false, true, " 현장 ");
    }

    @Test
    void 근태_구분은_그룹_처리방식만_받고_휴가_설정이_없다() {
        // #373: 근무 인정 구분은 처리방식 WORK 하나이고 동작은 코드 속성이 정한다(옛 BUSINESS_TRIP 등은 V116 에서 WORK 로 합침)
        var trip = new AttendanceCodeCreateRequest("SITE", "현장 출장", null, 50, true, "WORK", null,
                work("SCHEDULE", true, true, false, true));
        AttendanceCodeView v = service.create(E, CodeGroups.ATTENDANCE_TYPE, trip);
        assertThat(v.leave()).isNull();
        assertThat(v.work().workRecognition()).isEqualTo("SCHEDULE");
        assertThat(v.work().recordExempt()).isTrue();
        assertThat(v.work().displayName()).isEqualTo("현장");

        var wrong = new AttendanceCodeCreateRequest("W", "w", null, 1, true, "COMPANY", null);
        assertThatThrownBy(() -> service.create(E, CodeGroups.ATTENDANCE_TYPE, wrong)).isInstanceOf(CodeException.class);
        var oldName = new AttendanceCodeCreateRequest("O", "o", null, 1, true, "BUSINESS_TRIP", null,
                work("SCHEDULE", true, false, false, false));
        assertThatThrownBy(() -> service.create(E, CodeGroups.ATTENDANCE_TYPE, oldName)).isInstanceOf(CodeException.class);
    }

    @Test
    void 근무_인정_구분은_속성이_꼭_있고_사용_단위가_하나는_있어야_한다() {
        var noWork = new AttendanceCodeCreateRequest("A", "a", null, 1, true, "WORK", null);
        var noUnit = new AttendanceCodeCreateRequest("B", "b", null, 1, true, "WORK", null,
                work("RECORD", false, false, false, false));
        var badRecognition = new AttendanceCodeCreateRequest("C", "c", null, 1, true, "WORK", null,
                work("SOMETIMES", true, false, false, false));
        var exceptionWithWork = new AttendanceCodeCreateRequest("D", "d", null, 1, true, "ABSENT", null,
                work("RECORD", true, false, false, false));
        var leaveWithWork = new AttendanceCodeCreateRequest("E1", "e", null, 1, true, "COMPANY", dayOnly(true, null),
                work("RECORD", true, false, false, false));
        for (var req : List.of(noWork, noUnit, badRecognition, exceptionWithWork)) {
            assertThatThrownBy(() -> service.create(E, CodeGroups.ATTENDANCE_TYPE, req))
                    .isInstanceOfSatisfying(CodeException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> service.create(E, LEAVE, leaveWithWork)).isInstanceOf(CodeException.class);
        verify(works, never()).saveAndFlush(any());
    }

    @Test
    void 예외_신청_구분은_속성_없이_지금처럼_추가한다() {
        var outing = new AttendanceCodeCreateRequest("SHORT_OUT", "짧은 외출", null, 150, true, "OUTING", null);
        AttendanceCodeView v = service.create(E, CodeGroups.ATTENDANCE_TYPE, outing);
        assertThat(v.processType()).isEqualTo("OUTING");
        assertThat(v.work()).isNull();
        verify(works, never()).saveAndFlush(any());
    }

    @Test
    void 근태_구분_속성을_고치고_예외_신청_구분으로_바꾸면_속성을_지운다() {
        CommonCode c = new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "DISPATCH", "파견", null, 50, false, "WORK", T0);
        when(codes.findByEnterCdAndGroupCodeAndCode(E, CodeGroups.ATTENDANCE_TYPE, "DISPATCH"))
                .thenReturn(Optional.of(c));
        AttendanceTypeDetail stored = new AttendanceTypeDetail(E, "DISPATCH", T0);
        stored.change(WorkRecognition.SCHEDULE, true, false, false, true, true, false, true, "파견", T0);
        when(works.findByEnterCdAndCode(E, "DISPATCH")).thenReturn(Optional.of(stored));

        AttendanceCodeView v = service.update(E, CodeGroups.ATTENDANCE_TYPE, "DISPATCH",
                new AttendanceCodeUpdateRequest("파견", null, 50, true, "WORK", null, work("RECORD", true, true, true, false)));
        assertThat(v.active()).isTrue();
        assertThat(v.work().workRecognition()).isEqualTo("RECORD");
        assertThat(v.work().unitHour()).isTrue();
        assertThat(v.work().recordExempt()).isFalse();

        AttendanceCodeView absent = service.update(E, CodeGroups.ATTENDANCE_TYPE, "DISPATCH",
                new AttendanceCodeUpdateRequest("파견", null, 50, true, "ABSENT", null));
        assertThat(absent.work()).isNull();
        verify(works).delete(stored);
    }

    @Test
    void 기본_예외_신청_코드는_속성을_받지_않는다() {
        CommonCode late = new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "LATE", "지각", null, 120, true, "LATE", T0)
                .markSystem();
        when(codes.findByEnterCdAndGroupCodeAndCode(E, CodeGroups.ATTENDANCE_TYPE, "LATE")).thenReturn(Optional.of(late));
        assertThatThrownBy(() -> service.update(E, CodeGroups.ATTENDANCE_TYPE, "LATE",
                new AttendanceCodeUpdateRequest("지각", null, 120, true, "LATE", null,
                        work("RECORD", true, false, false, false))))
                .isInstanceOf(CodeException.class);
        AttendanceCodeView v = service.update(E, CodeGroups.ATTENDANCE_TYPE, "LATE",
                new AttendanceCodeUpdateRequest("늦은 출근", null, 120, true, "LATE", null));
        assertThat(v.name()).isEqualTo("늦은 출근");
        assertThat(v.work()).isNull();
    }

    @Test
    void 근태_구분을_삭제하면_속성도_지운다() {
        CommonCode c = new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "DAY_DUTY", "당직", null, 70, false, "WORK", T0);
        when(codes.findByEnterCdAndGroupCodeAndCode(E, CodeGroups.ATTENDANCE_TYPE, "DAY_DUTY"))
                .thenReturn(Optional.of(c));
        AttendanceTypeDetail d = new AttendanceTypeDetail(E, "DAY_DUTY", T0);
        d.change(WorkRecognition.NONE, false, false, true, false, true, false, false, "당직", T0);
        when(works.findByEnterCdAndCode(E, "DAY_DUTY")).thenReturn(Optional.of(d));

        service.delete(E, CodeGroups.ATTENDANCE_TYPE, "DAY_DUTY");

        verify(works).delete(d);
        verify(codes).delete(c);
    }

    @Test
    void 같은_이름_코드를_휴가_종류와_근태_구분에서_함께_켜면_경고한다() {
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(E, CodeGroups.ATTENDANCE_TYPE))
                .thenReturn(List.of(
                        new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "HEALTH_CHECKUP", "건강검진", null, 92, true, "WORK", T0),
                        new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "CIVIC_DUTY", "공민권 행사", null, 91, true, "WORK", T0),
                        new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "MILITARY_TRAINING", "훈련(예비군·민방위)", null,
                                90, false, "WORK", T0)));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(E, LEAVE))
                .thenReturn(List.of(
                        new CommonCode(E, LEAVE, "HEALTH_CHECKUP", "건강검진", null, 160, true, "COMPANY", T0),
                        new CommonCode(E, LEAVE, "CIVIC_DUTY", "공민권 행사", null, 150, false, "COMPANY", T0),
                        new CommonCode(E, LEAVE, "MILITARY_TRAINING", "훈련(예비군·민방위)", null, 140, true, "COMPANY", T0)));
        when(usages.countsByCode(any(), any())).thenReturn(Map.of());

        Map<String, Boolean> warn = service.list(E, CodeGroups.ATTENDANCE_TYPE).stream()
                .collect(java.util.stream.Collectors.toMap(AttendanceCodeView::code,
                        AttendanceCodeView::sameNameActiveElsewhere));
        assertThat(warn).containsEntry("HEALTH_CHECKUP", true).containsEntry("CIVIC_DUTY", false)
                .containsEntry("MILITARY_TRAINING", false);
        assertThat(service.list(E, LEAVE).stream().filter(AttendanceCodeView::sameNameActiveElsewhere)
                .map(AttendanceCodeView::code)).containsExactly("HEALTH_CHECKUP");
    }

    @Test
    void 근태_구분_속성은_세션_법인_것만_읽는다() {
        AttendanceTypeDetail mine = new AttendanceTypeDetail(E, "REMOTE", T0);
        mine.change(WorkRecognition.RECORD, true, false, false, false, true, false, false, "재택", T0);
        when(works.findByEnterCd(E)).thenReturn(List.of(mine));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(E, CodeGroups.ATTENDANCE_TYPE))
                .thenReturn(List.of(new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "REMOTE", "재택", null, 30, true,
                        "WORK", T0)));
        when(usages.countsByCode(any(), any())).thenReturn(Map.of());

        assertThat(service.list(E, CodeGroups.ATTENDANCE_TYPE).get(0).work().displayName()).isEqualTo("재택");
        verify(works).findByEnterCd(E);
        verify(works, never()).findByEnterCd("C002");
        assertThat(service.workDetail("C002", "REMOTE")).isEmpty();
        assertThatThrownBy(() -> service.list("C002", CodeGroups.ATTENDANCE_TYPE))
                .isInstanceOfSatisfying(CodeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 근태_구분_단건_조회는_같은_코드의_휴가_설정을_조회하지_않는다() {
        CommonCode attendanceType = new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "MATERNITY", "출산 근태", null,
                1, true, "OTHER", T0);
        when(codes.findByEnterCdAndGroupCodeAndCode(E, CodeGroups.ATTENDANCE_TYPE, "MATERNITY"))
                .thenReturn(Optional.of(attendanceType));

        AttendanceCodeView v = service.get(E, CodeGroups.ATTENDANCE_TYPE, "MATERNITY");

        assertThat(v.leave()).isNull();
        verify(leaves, never()).findByEnterCdAndCode(any(), any());
    }

    @Test
    void 근태코드_그룹이_아니면_404() {
        assertThatThrownBy(() -> service.list(E, "JOB_GRADE"))
                .isInstanceOfSatisfying(CodeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 다른_법인_그룹은_404() {
        assertThatThrownBy(() -> service.list("C002", LEAVE))
                .isInstanceOfSatisfying(CodeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 약정휴가를_수정한다() {
        when(codes.findByEnterCdAndGroupCodeAndCode(E, LEAVE, "REFRESH"))
                .thenReturn(Optional.of(stored("REFRESH", "COMPANY", false)));
        when(leaves.findByEnterCdAndCode(E, "REFRESH")).thenReturn(Optional.of(detail("REFRESH", true, "5")));

        var req = new AttendanceCodeUpdateRequest("리프레시 휴가", "근속 3년마다", 140, true, "COMPANY",
                new LeaveDetailRequest(true, true, false, true, true, new BigDecimal("3")));
        AttendanceCodeView v = service.update(E, LEAVE, "REFRESH", req);

        assertThat(v.name()).isEqualTo("리프레시 휴가");
        assertThat(v.leave().unitHalfDay()).isTrue();
        assertThat(v.leave().proofRequired()).isTrue();
        assertThat(v.leave().annualLimitDays()).isEqualByComparingTo("3");
    }

    @Test
    void 약정휴가를_삭제하면_상세_설정도_지운다() {
        CommonCode c = stored("REFRESH", "COMPANY", false);
        AttendanceLeaveType d = detail("REFRESH", true, "5");
        when(codes.findByEnterCdAndGroupCodeAndCode(E, LEAVE, "REFRESH")).thenReturn(Optional.of(c));
        when(leaves.findByEnterCdAndCode(E, "REFRESH")).thenReturn(Optional.of(d));

        service.delete(E, LEAVE, "REFRESH");

        verify(leaves).delete(d);
        verify(codes).delete(c);
    }

    @Test
    void 같은_코드의_근태_구분을_삭제해도_휴가_상세_설정은_보존한다() {
        CommonCode c = new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "REFRESH", "리프레시 근무", null, 1, true,
                "WORK", T0);
        when(codes.findByEnterCdAndGroupCodeAndCode(E, CodeGroups.ATTENDANCE_TYPE, "REFRESH"))
                .thenReturn(Optional.of(c));

        service.delete(E, CodeGroups.ATTENDANCE_TYPE, "REFRESH");

        verify(leaves, never()).findByEnterCdAndCode(any(), any());
        verify(leaves, never()).delete(any());
        verify(codes).delete(c);
    }

    @Test
    void 법정휴가_기본_코드는_삭제할_수_없다() {
        when(codes.findByEnterCdAndGroupCodeAndCode(E, LEAVE, "MATERNITY"))
                .thenReturn(Optional.of(stored("MATERNITY", "STATUTORY", true)));

        assertThatThrownBy(() -> service.delete(E, LEAVE, "MATERNITY"))
                .isInstanceOfSatisfying(CodeException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(codes, never()).delete(any());
        verify(leaves, never()).delete(any());
    }

    @Test
    void 법정휴가는_일수_유급_처리방식을_바꿀_수_없고_사용_단위는_고칠_수_있다() {
        when(codes.findByEnterCdAndGroupCodeAndCode(E, LEAVE, "FAMILY_CARE"))
                .thenReturn(Optional.of(stored("FAMILY_CARE", "STATUTORY", true)));
        when(leaves.findByEnterCdAndCode(E, "FAMILY_CARE")).thenReturn(Optional.of(detail("FAMILY_CARE", null, null)));

        var limit = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(true, false, false, null, false, new BigDecimal("10")));
        var paid = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(true, false, false, true, false, null));
        var type = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "COMPANY",
                new LeaveDetailRequest(true, false, false, null, false, null));
        for (var req : List.of(limit, paid, type)) {
            assertThatThrownBy(() -> service.update(E, LEAVE, "FAMILY_CARE", req))
                    .isInstanceOfSatisfying(CodeException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        }

        var units = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(true, false, true, null, true, null));
        AttendanceCodeView v = service.update(E, LEAVE, "FAMILY_CARE", units);
        assertThat(v.leave().unitHour()).isTrue();
        assertThat(v.leave().paid()).isNull();
        assertThat(v.processType()).isEqualTo("STATUTORY");
    }

    @Test
    void 표시_이름_사유_숨김_반반차_연속_사용_일수를_고친다() {
        when(codes.findByEnterCdAndGroupCodeAndCode(E, LEAVE, "FAMILY_CARE"))
                .thenReturn(Optional.of(stored("FAMILY_CARE", "STATUTORY", true)));
        when(leaves.findByEnterCdAndCode(E, "FAMILY_CARE")).thenReturn(Optional.of(detail("FAMILY_CARE", null, null)));

        var ok = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(true, false, false, null, false, null, true, "  휴가  ", false,
                        new BigDecimal("1"), new BigDecimal("5")));
        AttendanceCodeView v = service.update(E, LEAVE, "FAMILY_CARE", ok);
        assertThat(v.leave().unitQuarterDay()).isTrue();
        assertThat(v.leave().displayName()).isEqualTo("휴가");
        assertThat(v.leave().hideReason()).isFalse();
        assertThat(v.leave().minConsecutiveDays()).isEqualByComparingTo("1");
        assertThat(v.leave().maxConsecutiveDays()).isEqualByComparingTo("5");

        var blank = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(true, false, false, null, false, null, null, " ", null, null, null));
        v = service.update(E, LEAVE, "FAMILY_CARE", blank);
        assertThat(v.leave().displayName()).isNull();
        assertThat(v.leave().hideReason()).isTrue();

        var minOverMax = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(true, false, false, null, false, null, null, null, null,
                        new BigDecimal("5"), new BigDecimal("2")));
        assertThatThrownBy(() -> service.update(E, LEAVE, "FAMILY_CARE", minOverMax))
                .isInstanceOfSatisfying(CodeException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 반반차만_허용하는_휴가_설정은_거부한다() {
        when(codes.findByEnterCdAndGroupCodeAndCode(E, LEAVE, "FAMILY_CARE"))
                .thenReturn(Optional.of(stored("FAMILY_CARE", "STATUTORY", true)));
        when(leaves.findByEnterCdAndCode(E, "FAMILY_CARE")).thenReturn(Optional.of(detail("FAMILY_CARE", null, null)));
        var quarterOnly = new AttendanceCodeUpdateRequest("가족돌봄휴가", null, 50, true, "STATUTORY",
                new LeaveDetailRequest(false, false, false, null, false, null, true, null, null, null, null));

        assertThatThrownBy(() -> service.update(E, LEAVE, "FAMILY_CARE", quarterOnly))
                .isInstanceOfSatisfying(CodeException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("종일·반차·시간 단위");
    }

    @Test
    void 법정휴가는_조회일_기준_법정_기준값을_보이고_없으면_값이_비어_있다() {
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(E, LEAVE))
                .thenReturn(List.of(stored("FAMILY_CARE", "STATUTORY", true), stored("REFRESH", "COMPANY", false)));
        when(leaves.findByEnterCd(E)).thenReturn(List.of(detail("FAMILY_CARE", null, null), detail("REFRESH", true, "5")));
        LegalRateRow row = new LegalRateRow("FAMILY_CARE_LEAVE_DAYS_PER_YEAR", LocalDate.of(2020, 1, 1), null,
                new BigDecimal("10"), "DAYS", "남녀고용평등법 제22조의2", null);
        when(legalRates.findEffective("FAMILY_CARE_LEAVE_DAYS_PER_YEAR", TODAY)).thenReturn(Optional.of(row));

        List<AttendanceCodeView> list = service.list(E, LEAVE);

        List<LegalValue> legal = list.get(0).leave().legalValues();
        assertThat(legal).extracting(LegalValue::itemCode)
                .containsExactly("FAMILY_CARE_LEAVE_DAYS_PER_YEAR", "FAMILY_CARE_LEAVE_PAID_DAYS");
        assertThat(legal.get(0).value()).isEqualByComparingTo("10");
        assertThat(legal.get(1).value()).isNull();
        assertThat(list.get(1).leave().legalValues()).isEmpty();
    }

    @Test
    void 참조_건수를_공통코드_참조_목록에서_센다() {
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(E, CodeGroups.ATTENDANCE_TYPE))
                .thenReturn(List.of(new CommonCode(E, CodeGroups.ATTENDANCE_TYPE, "REMOTE", "재택", null, 1, true,
                        "REMOTE", T0)));
        when(usages.countsByCode(any(), any())).thenReturn(Map.of());

        AttendanceCodeView v = service.list(E, CodeGroups.ATTENDANCE_TYPE).get(0);
        assertThat(v.inUse()).isFalse();
        assertThat(v.leave()).isNull();
    }
}
