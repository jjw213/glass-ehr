package com.glassehr.ops;

import com.glassehr.tenant.DbTenantModuleResolver;
import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.SensitiveFields;
import com.glassehr.tenant.SensitivePurges;
import com.glassehr.tenant.SensitivePurges.Step;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 읽기 전용 기간이 끝난 뒤 민감정보 삭제 배치(#432). 매일 한 번, 지울 칸({@link SensitiveFields})이 있는 모듈마다:
 * 모듈 정책 민감정보 '삭제'이고 꺼진 모듈이면 안내 7일 → 지우는 날 이후 첫 실행에서 삭제, 안내 중 재구독·정책 변경이면 취소.
 * 판단은 {@link SensitivePurges#plan}. 고객사마다 한 트랜잭션에서 고객사 행을 잠그고(고객사 정책 {@code setTenant}·전체
 * 기본값 {@code setDefault}(모든 고객사 행 잠금)·모듈 켜기/끄기 {@code OpsTenantService.setModule}·키 교체와 같은 잠금)
 * 정책·모듈 상태를 다시 읽은 뒤 지운다(상태 확인부터 삭제 완료까지 재구독·정책 변경과 직렬화). 한 고객사가 실패해도 다른 고객사는 계속한다.
 * 감사 기록(ops_audit_log)에 고객사·모듈·정책을 정한 사람·칸 종류별 건수를 남긴다(실행 시각 = occurred_at). 값은 남기지 않는다.
 * 운영자 안내는 운영 알림({@link OpsNotifier}), 고객사 관리자 안내는 로그인 데이터 {@code sensitivePurges}(화면 띠).
 */
@Component
public class SensitivePurgeJob {

    private static final Logger log = LoggerFactory.getLogger(SensitivePurgeJob.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final DbTenantModuleResolver modules;
    private final ModulePolicies policies;
    private final SensitivePurges purges;
    private final OpsAudit audit;
    private final OpsNotifier notifier;
    private final Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));

    public SensitivePurgeJob(JdbcTemplate jdbc, TransactionTemplate tx, DbTenantModuleResolver modules,
            ModulePolicies policies, SensitivePurges purges, OpsAudit audit, OpsNotifier notifier) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.modules = modules;
        this.policies = policies;
        this.purges = purges;
        this.audit = audit;
        this.notifier = notifier;
    }

    @Scheduled(cron = "${glassehr.sensitive-purge.cron:0 10 4 * * *}", zone = "Asia/Seoul")
    public void scheduled() {
        run(LocalDate.now(clock));
    }

    /** 오늘(Asia/Seoul) 실행. 돌려주는 값 = 실행한 일(안내·취소·삭제) 수. 여러 번 불러도 같은 날 결과는 같다. */
    public int run(LocalDate today) {
        int done = 0;
        for (String tenantId : jdbc.queryForList("SELECT tenant_id FROM tenant WHERE destroyed_at IS NULL"
                + " ORDER BY tenant_id", String.class)) {
            try {
                List<String> notes = tx.execute(s -> process(tenantId, today));
                for (String n : notes == null ? List.<String>of() : notes) {
                    notifier.send(n); // 커밋 뒤에 보낸다(되돌려진 일을 알리지 않게)
                    done++;
                }
            } catch (RuntimeException e) {
                log.warn("민감정보 삭제 배치 실패: tenant={}, {}", tenantId, e.getClass().getSimpleName());
            }
        }
        return done;
    }

    /** 한 고객사. 고객사 행 잠금 뒤 판단·실행. 돌려주는 값 = 운영자 알림 문구(개인정보·값 없음). */
    List<String> process(String tenantId, LocalDate today) {
        jdbc.queryForList("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class, tenantId);
        List<String> notes = new ArrayList<>();
        for (String m : SensitiveFields.modules()) {
            LocalDate end = modules.readOnlyEnd(tenantId, m, today);
            boolean delete = policies.policy(tenantId, m).deleteSensitiveAfter();
            for (Step s : SensitivePurges.plan(today, end, delete, purges.rows(tenantId, m))) {
                switch (s.kind()) {
                    case NOTICE -> {
                        purges.notice(tenantId, m, s.readonlyEnd(), today, s.purgeOn());
                        String d = "모듈 " + m + ", 읽기 전용 마지막 날 " + s.readonlyEnd() + ", 지우는 날 " + s.purgeOn();
                        audit.record(OpsAudit.SYSTEM, tenantId, OpsAudit.Action.SENSITIVE_PURGE_NOTICE, d, null);
                        notes.add("[민감정보 삭제 안내] 고객사 " + tenantId + " — " + d + " (" + labels(m) + ")");
                    }
                    case CANCEL -> {
                        purges.cancel(tenantId, m, s.readonlyEnd());
                        String d = "모듈 " + m + ", 읽기 전용 마지막 날 " + s.readonlyEnd() + ", 사유 "
                                + (!delete ? "정책 유지" : "재구독·기간 변경");
                        audit.record(OpsAudit.SYSTEM, tenantId, OpsAudit.Action.SENSITIVE_PURGE_CANCEL, d, null);
                        notes.add("[민감정보 삭제 취소] 고객사 " + tenantId + " — " + d);
                    }
                    case PURGE -> {
                        String by = policies.setBy(tenantId, m, ModulePolicies.SENSITIVE_AFTER_READONLY);
                        Map<String, Integer> counts = purges.purge(tenantId, m, s.readonlyEnd(), by);
                        String d = "모듈 " + m + ", 정책 " + (by == null ? "-" : by) + ", "
                                + SensitivePurges.countsText(counts);
                        audit.record(OpsAudit.SYSTEM, tenantId, OpsAudit.Action.SENSITIVE_PURGE, d, null);
                        notes.add("[민감정보 삭제] 고객사 " + tenantId + " — " + d);
                    }
                    default -> throw new IllegalStateException();
                }
            }
        }
        return notes;
    }

    private static String labels(String moduleId) {
        return String.join(", ", SensitiveFields.of(moduleId).stream().map(SensitiveFields::label).toList());
    }
}
