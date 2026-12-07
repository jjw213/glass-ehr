package com.glassehr.trial;

import com.glassehr.ops.OpsAudit;
import com.glassehr.ops.OpsNotifier;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 무료체험 만료 처리(#178, docs/saas-design.md 2.2). {@code glassehr.trial.check-cron}(기본 매시 정각, 서울)마다 돈다.
 * <ol>
 *   <li>만료 7일·1일 전 안내: 체험 신청으로 만든 고객사에 한 번씩 운영자 텔레그램 알림(이메일 발송 수단이 없어 고객에게는 화면 배너로 안내).</li>
 *   <li>만료: 체험 종료 시각이 지난 TRIAL 고객사를 SUSPENDED 로 바꾼다(로그인은 종료 시각부터 이미 거부된다 — Tenant.usableAt).
 *       정식 전환은 운영자가 콘솔에서 ACTIVE 로 바꾼다.</li>
 *   <li>개인정보 파기(개인정보 보호법 제21조): 거절한 신청, 정지·해지된 체험 고객사의 신청은 {@code glassehr.trial.privacy-retention-days}
 *       (기본 30일, 동의 화면에 적은 보유기간) 뒤 담당자 이름·이메일·연락처를 지운다. 정식 전환(ACTIVE)한 고객사의 담당자 정보는 계약 동안 둔다.</li>
 * </ol>
 */
@Component
public class TrialLifecycleJob {

    /** 한 번 돌 때 처리한 건수. */
    public record Result(int noticesD7, int noticesD1, int expired, int purged) {
    }

    private final JdbcTemplate jdbc;
    private final OpsAudit audit;
    private final OpsNotifier notifier;
    private final int retentionDays;
    private final Clock clock;

    public TrialLifecycleJob(JdbcTemplate jdbc, OpsAudit audit, OpsNotifier notifier,
            @Value("${glassehr.trial.privacy-retention-days:30}") int retentionDays) {
        if (retentionDays < 0) {
            throw new IllegalArgumentException("glassehr.trial.privacy-retention-days 는 0 이상이어야 해요");
        }
        this.jdbc = jdbc;
        this.audit = audit;
        this.notifier = notifier;
        this.retentionDays = retentionDays;
        this.clock = Clock.system(ZoneId.of("Asia/Seoul"));
    }

    @Scheduled(cron = "${glassehr.trial.check-cron:0 0 * * * *}", zone = "Asia/Seoul")
    public void scheduled() {
        run(LocalDateTime.now(clock));
    }

    /** 안내할 차례. 7일 전 안내는 1일 전 안내와 겹치면(이미 1일 이내) 1일 전 안내만 보낸다. */
    enum Notice {
        NONE, D7, D1
    }

    static Notice noticeDue(LocalDateTime now, LocalDateTime endsAt, boolean d7Sent, boolean d1Sent) {
        if (endsAt == null || !now.isBefore(endsAt)) {
            return Notice.NONE;
        }
        if (!d1Sent && !now.plusDays(1).isBefore(endsAt)) {
            return Notice.D1;
        }
        if (!d7Sent && !d1Sent && !now.plusDays(7).isBefore(endsAt)) {
            return Notice.D7;
        }
        return Notice.NONE;
    }

    private record Due(long applicationId, String tenantId, String tenantName, LocalDateTime endsAt, boolean d7,
            boolean d1) {
    }

    public Result run(LocalDateTime now) {
        int d7 = 0;
        int d1 = 0;
        List<Due> dues = jdbc.query("SELECT a.application_id, t.tenant_id, t.tenant_name, t.trial_ends_at,"
                + " a.notice_d7_at, a.notice_d1_at FROM trial_application a JOIN tenant t ON t.tenant_id = a.tenant_id"
                + " WHERE a.status = 'CREATED' AND t.status = 'TRIAL' AND a.notice_d1_at IS NULL",
                (rs, i) -> new Due(rs.getLong("application_id"), rs.getString("tenant_id"), rs.getString("tenant_name"),
                        rs.getTimestamp("trial_ends_at").toLocalDateTime(), rs.getTimestamp("notice_d7_at") != null,
                        rs.getTimestamp("notice_d1_at") != null));
        for (Due d : dues) {
            Notice n = noticeDue(now, d.endsAt(), d.d7(), d.d1());
            if (n == Notice.NONE) {
                continue;
            }
            String col = n == Notice.D1 ? "notice_d1_at" : "notice_d7_at";
            // 여러 서버가 같이 돌아도 한 번만 보내게, 표시를 먼저 바꾼 서버만 보낸다.
            int won = jdbc.update("UPDATE trial_application SET " + col + " = ? WHERE application_id = ? AND " + col
                    + " IS NULL", Timestamp.valueOf(now), d.applicationId());
            if (won == 0) {
                continue;
            }
            notifier.send("[무료체험] " + d.tenantId() + "(" + d.tenantName() + ") 체험이 " + d.endsAt().toLocalDate()
                    + "에 끝나요(" + (n == Notice.D1 ? "1일" : "7일") + " 전 안내). 정식 전환은 콘솔에서 ACTIVE 로 바꿔 주세요");
            if (n == Notice.D1) {
                d1++;
            } else {
                d7++;
            }
        }

        int expired = 0;
        List<String> ended = jdbc.queryForList("SELECT tenant_id FROM tenant WHERE status = 'TRIAL' AND trial_ends_at <= ?",
                String.class, Timestamp.valueOf(now));
        for (String tenantId : ended) {
            int n = jdbc.update("UPDATE tenant SET status = 'SUSPENDED', updated_at = SYSTIMESTAMP WHERE tenant_id = ?"
                    + " AND status = 'TRIAL' AND trial_ends_at <= ?", tenantId, Timestamp.valueOf(now));
            if (n == 0) {
                continue;
            }
            jdbc.update("UPDATE trial_application SET expired_at = ? WHERE tenant_id = ? AND expired_at IS NULL",
                    Timestamp.valueOf(now), tenantId);
            audit.record(OpsAudit.SYSTEM, tenantId, OpsAudit.Action.TRIAL_EXPIRE, "TRIAL→SUSPENDED: 체험 기간 종료", null);
            notifier.send("[무료체험] " + tenantId + " 체험 기간이 끝나 일시 정지했어요. 정식 전환은 콘솔에서 ACTIVE 로 바꿔 주세요");
            expired++;
        }

        Timestamp cutoff = Timestamp.valueOf(now.minusDays(retentionDays));
        int purged = jdbc.update("UPDATE trial_application SET contact_name = NULL, email = NULL, phone = NULL,"
                + " password_hash = NULL, client_ip = NULL, purged_at = ? WHERE purged_at IS NULL AND ("
                + " (status = 'REJECTED' AND decided_at <= ?)"
                + " OR (status = 'CREATED' AND expired_at <= ? AND tenant_id IN"
                + "     (SELECT tenant_id FROM tenant WHERE status IN ('SUSPENDED', 'TERMINATED'))))",
                Timestamp.valueOf(now), cutoff, cutoff);
        return new Result(d7, d1, expired, purged);
    }
}
