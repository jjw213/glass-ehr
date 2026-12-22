package com.glassehr.workperiod;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.workperiod.WorkPeriodStore.CorrectionRow;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 마감 후 수정 요청(docs/common-parts-design.md 5.4). 결재 유형 PERIOD_CORRECTION.
 * 승인돼도 자동 반영하지 않고 담당자 작업 목록(APPROVED)에 올린다. 담당자가 되돌리기(REVERT: 먼저 5.3 되돌리기로
 * 잠금을 푼 뒤) 또는 다음 월 소급(RETRO) 중 하나로 처리했다고 기록한다.
 */
@Service
public class PeriodCorrectionService implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "PERIOD_CORRECTION";
    static final int CONTENT_MAX = 1000;

    private final WorkPeriodStore store;
    private final WorkPeriodGuard guard;
    private final ApprovalService approvals;

    /** 결재 서비스가 이 핸들러 목록을 받으므로 순환을 끊으려고 지연 주입한다. */
    public PeriodCorrectionService(WorkPeriodStore store, WorkPeriodGuard guard, @Lazy ApprovalService approvals) {
        this.store = store;
        this.guard = guard;
        this.approvals = approvals;
    }

    public enum Resolution {
        REVERT, RETRO
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    /** 근태 모듈 결재(#287). 근태가 꺼진 고객사에서는 진행 중 문서를 조회만 한다. */
    @Override
    public String module() {
        return com.glassehr.tenant.TenantModules.ATTENDANCE;
    }

    @Override
    public String label() {
        return "마감 후 수정 요청";
    }

    /** 마감(잠긴) 월에만 낸다. 본인 사원으로만 내고 결재를 올린다. */
    @Transactional
    public CorrectionRow submit(AuthUser user, WorkPeriodKind kind, YearMonth month, String content) {
        if (user.empId() == null) {
            throw WorkPeriodException.forbidden("사원 정보가 있는 계정만 수정 요청을 낼 수 있어요");
        }
        String text = content == null ? "" : content.strip();
        if (text.isEmpty()) {
            throw WorkPeriodException.badRequest("고쳐야 할 내용을 적어 주세요");
        }
        if (text.length() > CONTENT_MAX) {
            throw WorkPeriodException.badRequest("내용은 " + CONTENT_MAX + "자까지 적을 수 있어요");
        }
        if (!guard.isLocked(user.enterCd(), kind, month)) {
            throw WorkPeriodException.conflict(month + " " + kind.label() + "은 아직 마감되지 않았어요. 직접 고쳐 주세요");
        }
        long id = store.insertCorrection(user.enterCd(), kind, month, user.empId(), user.loginId(), text);
        approvals.submit(user.enterCd(), REQUEST_TYPE, id, month + " " + kind.label() + " 마감 후 수정 요청",
                user.empId());
        return find(user.enterCd(), id);
    }

    /** 담당자 작업 목록: 처리 권한이 있는 종류만. status 가 null 이면 전체. */
    public List<CorrectionRow> list(AuthUser user, String status) {
        List<WorkPeriodKind> kinds = Arrays.stream(WorkPeriodKind.values())
                .filter(k -> user.has(k.closePermission())).toList();
        return store.corrections(user.enterCd(), status, kinds);
    }

    @Transactional
    public CorrectionRow resolve(AuthUser user, long id, Resolution resolution, String note) {
        if (resolution == null) {
            throw WorkPeriodException.badRequest("처리 방식(REVERT 또는 RETRO)을 보내 주세요");
        }
        String memo = note == null || note.isBlank() ? null : note.strip();
        if (memo != null && memo.length() > WorkPeriodService.REASON_MAX) {
            throw WorkPeriodException.badRequest("메모는 " + WorkPeriodService.REASON_MAX + "자까지 적을 수 있어요");
        }
        CorrectionRow c = find(user.enterCd(), id);
        if (!user.has(c.kind().closePermission())) {
            throw WorkPeriodException.forbidden(c.kind().label() + " 수정 요청을 처리할 권한이 없어요");
        }
        if (!"APPROVED".equals(c.status())) {
            throw WorkPeriodException.conflict("승인된 요청만 처리할 수 있어요(지금: " + c.status() + ")");
        }
        if (resolution == Resolution.REVERT && guard.isLocked(user.enterCd(), c.kind(), c.month())) {
            throw WorkPeriodException.conflict("먼저 " + c.month() + " " + c.kind().label()
                    + " 마감을 되돌린 뒤(사유 필수) 처리해 주세요");
        }
        if (store.resolveCorrection(user.enterCd(), id, resolution.name(), memo, user.loginId()) == 0) {
            throw WorkPeriodException.conflict("다른 사람이 먼저 처리했어요. 새로 불러와 주세요");
        }
        return find(user.enterCd(), id);
    }

    private CorrectionRow find(String enterCd, long id) {
        return store.correction(enterCd, id)
                .orElseThrow(() -> WorkPeriodException.notFound("수정 요청이 없어요: " + id));
    }

    @Override
    public Object requestDetail(String enterCd, long requestRef) {
        return store.correction(enterCd, requestRef).orElse(null);
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        decide(enterCd, requestRef, "APPROVED");
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        decide(enterCd, requestRef, "REJECTED");
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        decide(enterCd, requestRef, "WITHDRAWN");
    }

    private void decide(String enterCd, long id, String status) {
        if (store.decideCorrection(enterCd, id, status) == 0) {
            throw new IllegalStateException("대기 중인 마감 후 수정 요청이 없어요: " + id);
        }
    }
}
