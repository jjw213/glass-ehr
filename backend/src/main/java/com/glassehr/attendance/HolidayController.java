package com.glassehr.attendance;

import com.glassehr.attendance.HolidayDtos.CompanyHolidayRequest;
import com.glassehr.attendance.HolidayDtos.HolidayView;
import com.glassehr.attendance.HolidayDtos.ImportResult;
import com.glassehr.attendance.HolidayDtos.SubstitutionRequest;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 휴일 달력 API(#26).
 * <ul>
 *   <li>GET    /api/attendance/holidays?year= — 그 해 휴일 달력(기본 올해)</li>
 *   <li>POST   /api/attendance/holidays/import — 사람이 넣은 공휴일 CSV 불러오기(text/csv, {@link PublicHolidayCsv})</li>
 *   <li>POST   /api/attendance/holidays/company — 회사휴일 등록</li>
 *   <li>POST   /api/attendance/holidays/substitutions — 휴일 대체 등록(근로자대표 서면합의 필수)</li>
 *   <li>DELETE /api/attendance/holidays/{id} — 앞으로 올 회사휴일·휴일 대체 취소</li>
 * </ul>
 * 서면합의 등록·조회는 #27 {@link LaborAgreementController}(/api/attendance/agreements)가 맡는다.
 * 권한(#19): 달력 조회는 로그인 사용자 모두(개인정보 없음). 그 밖의 등록·취소는
 * {@link Permission#EMP_WRITE}(관리자·인사). 등록자는 서버가 확인한 {@link AuthUser}에서 받는다.
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance")
@Screen("holidays") // 회사휴일 삭제·휴일 대체 취소(DELETE)는 화면 삭제 권한(#249)
public class HolidayController {

    private final HolidayService service;

    public HolidayController(HolidayService service) {
        this.service = service;
    }

    @RequiresPermission
    @GetMapping("/holidays")
    public List<HolidayView> year(@RequestParam(name = "year", required = false) Integer year, AuthUser user) {
        return service.year(user.enterCd(), year != null ? year : service.today().getYear());
    }

    /** 공휴일 CSV 는 세션의 현재 법인 달력에만 넣는다(#125). */
    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping(value = "/holidays/import", consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE})
    public ImportResult importCsv(@RequestBody String csv, AuthUser user) {
        return service.importPublicHolidays(user.enterCd(), csv, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/holidays/company")
    @ResponseStatus(HttpStatus.CREATED)
    public HolidayView company(@Valid @RequestBody CompanyHolidayRequest req, AuthUser user) {
        return service.createCompanyHoliday(user.enterCd(), req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/holidays/substitutions")
    @ResponseStatus(HttpStatus.CREATED)
    public HolidayView substitute(@Valid @RequestBody SubstitutionRequest req, AuthUser user) {
        return service.substitute(user.enterCd(), req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @DeleteMapping("/holidays/{holidayId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long holidayId, AuthUser user) {
        service.delete(user.enterCd(), holidayId);
    }
}
