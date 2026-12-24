package com.glassehr.code;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.code.WorkRecognition.Unit;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/**
 * 근태 구분 속성 조합별 근무 인정 결과(#373). 근무일정 480분(8시간), 출퇴근 기록 300분(5시간), 시간 단위 신청 120분.
 * 값은 회사 운영 속성으로 정한 가짜 사례이고 법정 수치가 아니다.
 */
class WorkRecognitionTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 24, 9, 0);
    private static final int SCHEDULED = 480;
    private static final int RECORDED = 300;
    private static final int REQUESTED = 120;

    private static AttendanceTypeDetail code(WorkRecognition r, boolean day, boolean half, boolean hour,
            boolean exempt) {
        AttendanceTypeDetail d = new AttendanceTypeDetail("C001", "X", T0);
        d.change(r, day, half, hour, exempt, true, false, false, null, T0);
        return d;
    }

    @Test
    void 출장_간주_종일은_기록과_관계없이_근무일정을_인정하고_누락_표시를_안_한다() {
        AttendanceTypeDetail trip = code(WorkRecognition.SCHEDULE, true, true, false, true);
        assertThat(trip.recognizedMinutes(Unit.DAY, SCHEDULED, null, 0)).isEqualTo(480);
        assertThat(trip.recognizedMinutes(Unit.DAY, SCHEDULED, RECORDED, 0)).isEqualTo(480);
        assertThat(trip.recognizedMinutes(Unit.HALF_DAY, SCHEDULED, null, 0)).isEqualTo(240);
        assertThat(trip.flagsMissingRecord()).isFalse();
    }

    @Test
    void 반일_간주는_근무일정의_절반을_분_단위로_내린다() {
        AttendanceTypeDetail trip = code(WorkRecognition.SCHEDULE, false, true, false, true);
        assertThat(trip.recognizedMinutes(Unit.HALF_DAY, 485, null, 0)).isEqualTo(242);
    }

    @Test
    void 외근_기록대로_시간은_출퇴근_기록만큼만_인정하고_누락을_표시한다() {
        AttendanceTypeDetail outside = code(WorkRecognition.RECORD, false, false, true, false);
        assertThat(outside.recognizedMinutes(Unit.HOUR, SCHEDULED, RECORDED, REQUESTED)).isEqualTo(300);
        assertThat(outside.recognizedMinutes(Unit.HOUR, SCHEDULED, null, REQUESTED)).isZero();
        assertThat(outside.flagsMissingRecord()).isTrue();
    }

    @Test
    void 재택_기록대로_종일은_기록이_없으면_인정하지_않는다() {
        AttendanceTypeDetail remote = code(WorkRecognition.RECORD, true, false, false, false);
        assertThat(remote.recognizedMinutes(Unit.DAY, SCHEDULED, RECORDED, 0)).isEqualTo(300);
        assertThat(remote.recognizedMinutes(Unit.DAY, SCHEDULED, null, 0)).isZero();
    }

    @Test
    void 교육_간주_시간은_신청_구간을_인정하되_근무일정을_넘기지_않는다() {
        AttendanceTypeDetail edu = code(WorkRecognition.SCHEDULE, true, false, true, false);
        assertThat(edu.recognizedMinutes(Unit.HOUR, SCHEDULED, null, REQUESTED)).isEqualTo(120);
        assertThat(edu.recognizedMinutes(Unit.HOUR, SCHEDULED, null, 600)).isEqualTo(480);
        assertThat(edu.recognizedMinutes(Unit.DAY, SCHEDULED, null, 0)).isEqualTo(480);
        assertThat(edu.flagsMissingRecord()).isTrue();
    }

    @Test
    void 당직_근무로_보지_않음은_기록이_있어도_0분이다() {
        AttendanceTypeDetail duty = code(WorkRecognition.NONE, false, false, true, false);
        assertThat(duty.recognizedMinutes(Unit.HOUR, SCHEDULED, RECORDED, REQUESTED)).isZero();
    }

    @Test
    void 같은_당직이라도_회사가_간주로_정하면_인정한다() {
        AttendanceTypeDetail duty = code(WorkRecognition.SCHEDULE, false, false, true, true);
        assertThat(duty.recognizedMinutes(Unit.HOUR, SCHEDULED, null, REQUESTED)).isEqualTo(120);
        assertThat(duty.flagsMissingRecord()).isFalse();
    }

    @Test
    void 코드가_허용하지_않는_단위는_거부한다() {
        AttendanceTypeDetail remote = code(WorkRecognition.RECORD, true, false, false, false);
        assertThatThrownBy(() -> remote.recognizedMinutes(Unit.HOUR, SCHEDULED, RECORDED, REQUESTED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> remote.recognizedMinutes(Unit.HALF_DAY, SCHEDULED, RECORDED, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 음수_분은_거부한다() {
        assertThatThrownBy(() -> WorkRecognition.RECORD.recognizedMinutes(Unit.DAY, SCHEDULED, -1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
