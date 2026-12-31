package com.glassehr.auth;

import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 개인정보 조회 로그 기록. 별도 트랜잭션(REQUIRES_NEW)으로 커밋해 호출한 쪽이 예외로 끝나도 로그는 남는다.
 * 원문을 돌려주기 전에 부른다(로그를 못 남기면 예외가 나서 원문도 나가지 않음).
 */
@Component
public class PrivacyAccessLogger {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PrivacyAccessLogRepository logs;
    private final EnterCompanyRepository companies;
    private final Clock clock;

    @Autowired
    public PrivacyAccessLogger(PrivacyAccessLogRepository logs, EnterCompanyRepository companies) {
        this(logs, companies, Clock.system(SEOUL));
    }

    PrivacyAccessLogger(PrivacyAccessLogRepository logs, EnterCompanyRepository companies, Clock clock) {
        this.logs = logs;
        this.companies = companies;
        this.clock = clock.withZone(SEOUL);
    }

    /** 로그인한 사용자의 접근 한 건. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(AuthUser user, Long targetEmpId, PrivacyAccessLog.Item item, PrivacyAccessLog.Action action,
            PrivacyAccessLog.Result result, String requestPath) {
        logs.save(row(user, targetEmpId, item, action, result, requestPath, LocalDateTime.now(clock)));
    }

    /** 사유를 받아 여는 열람 한 건(타각 좌표, #395). 사유·타각 id 를 함께 남긴다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logWithReason(AuthUser user, Long targetEmpId, Long targetPunchId, String reason,
            PrivacyAccessLog.Item item, PrivacyAccessLog.Result result, String requestPath) {
        logs.save(row(user, targetEmpId, item, PrivacyAccessLog.Action.VIEW, result, requestPath,
                LocalDateTime.now(clock)).withReason(reason, targetPunchId));
    }

    /** 지급 계좌 원문 파일은 다운로드 목적도 함께 기록한다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logTransfer(AuthUser user, List<Long> ids, String reason, String path) {
        LocalDateTime now = LocalDateTime.now(clock);
        for (Long id : ids) {
            logs.save(row(user, id, PrivacyAccessLog.Item.PAY_ACCOUNT, PrivacyAccessLog.Action.DOWNLOAD,
                    PrivacyAccessLog.Result.SUCCESS, path, now).withReason(reason, null));
        }
    }

    /** 다운로드처럼 대상이 여럿이면 대상마다 한 행(같은 시각). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logEach(AuthUser user, List<Long> targetEmpIds, PrivacyAccessLog.Item item,
            PrivacyAccessLog.Action action, String requestPath) {
        LocalDateTime now = LocalDateTime.now(clock);
        for (Long id : targetEmpIds) {
            logs.save(row(user, id, item, action, PrivacyAccessLog.Result.SUCCESS, requestPath, now));
        }
    }

    /**
     * 사용자 지원 전환 중이면(#198, docs/support-login-design.md 4.3) accessor = 실제로 본 관리자, subject_login_id = 화면에
     * 보인 대상자, support_id 를 채운다. 역할은 실제 적용된 대상자 역할이다. 호출처는 바꾸지 않는다.
     */
    private static PrivacyAccessLog row(AuthUser user, Long targetEmpId, PrivacyAccessLog.Item item,
            PrivacyAccessLog.Action action, PrivacyAccessLog.Result result, String requestPath, LocalDateTime at) {
        SupportContext s = user.support();
        return new PrivacyAccessLog(user.enterCd(), user.homeEnterCd(), s == null ? user.loginId() : s.actorLoginId(),
                user.rolesText(), targetEmpId, item, action, result, user.clientIp(), requestPath, at,
                s == null ? null : s.supportId(), s == null ? null : user.loginId());
    }

    /**
     * 로그인하지 않았거나 등록되지 않은 사용자의 시도(거부). accessorId 는 보낸 값(없으면 anonymous).
     * 법인은 세션·헤더의 값이 enter_company 에 있을 때만 쓰고, 알 수 없으면 기본 법인(C001) 로그로 남긴다
     * (enter_cd 는 NOT NULL·FK 라 없는 법인 코드로는 행을 남길 수 없다).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logAnonymousDenied(String enterCd, String accessorId, String clientIp, Long targetEmpId,
            PrivacyAccessLog.Item item, PrivacyAccessLog.Action action, String requestPath) {
        String id = accessorId == null || accessorId.isBlank() ? "anonymous" : accessorId.strip();
        String ent = EnterCompany.isValidCode(enterCd) && companies.existsById(enterCd) ? enterCd
                : EnterCompany.DEFAULT_ENTER_CD;
        logs.save(new PrivacyAccessLog(ent, ent, id, null, targetEmpId, item, action, PrivacyAccessLog.Result.DENIED,
                clientIp, requestPath, LocalDateTime.now(clock)));
    }
}
