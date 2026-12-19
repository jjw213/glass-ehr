package com.glassehr.attendance;

import com.glassehr.attendance.PunchDtos.PunchRequest;
import com.glassehr.attendance.PunchDtos.PunchView;
import com.glassehr.attendance.PunchDtos.TodayView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 출퇴근 기록 API(#28).
 * <ul>
 *   <li>POST /api/attendance/punches — 내 출근·퇴근 한 건 추가(서버 시각 기록)</li>
 *   <li>GET  /api/attendance/punches/today — 오늘 내 기록과 출근 시각·근무 경과 시간</li>
 * </ul>
 * 원시 기록 수정·삭제 API는 두지 않는다(정정은 별도 이슈). 권한(#19): 로그인 사용자 본인 기록만.
 * 사원은 서버가 확인한 {@link AuthUser#empId()}로 정한다.
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/punches")
@Screen({"attendance", "home"}) // 출퇴근 위젯은 오늘 근무·홈 화면에 있다(#249)
public class PunchController {

    private final PunchService service;

    public PunchController(PunchService service) {
        this.service = service;
    }

    /**
     * 웹 기록은 201 + 기록. 휴대폰 GPS 기록(#73, source=MOBILE_WEB)은 정확도가 기준보다 나쁘면 저장하지 않고
     * 202 + 재측정 안내({@link PunchDtos.RetryView})를 돌려준다.
     */
    @RequiresPermission
    @PostMapping
    public ResponseEntity<Object> punch(@Valid @RequestBody PunchRequest req, AuthUser user) {
        if (req.source() == null || req.source() == AttendancePunch.Source.WEB) {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(service.punch(user.enterCd(), user.empId(), user.loginId(), req));
        }
        PunchService.Outcome o = service.record(user.enterCd(), user.empId(), user.loginId(), req);
        return o.punch() != null ? ResponseEntity.status(HttpStatus.CREATED).body(o.punch())
                : ResponseEntity.status(HttpStatus.ACCEPTED).body(o.retry());
    }

    @RequiresPermission
    @GetMapping("/today")
    public TodayView today(AuthUser user) {
        return service.today(user.enterCd(), user.empId());
    }
}
