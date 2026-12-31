package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.ops.OpsAudit;
import com.glassehr.tenant.SensitivePurges.Kind;
import com.glassehr.tenant.SensitivePurges.Row;
import com.glassehr.tenant.SensitivePurges.Step;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 민감정보 삭제 판단(#432, {@link SensitivePurges#plan}). 읽기 전용 마지막 날 3월 10일 → 지우는 날 3월 11일, 안내는 3월 4일부터.
 */
class SensitivePurgesPlanTest {

    private static final LocalDate END = LocalDate.of(2026, 3, 10);

    private static LocalDate d(int day) {
        return LocalDate.of(2026, 3, day);
    }

    @Test
    void 정책이_유지면_아무것도_하지_않는다() {
        assertThat(SensitivePurges.plan(d(11), END, false, List.of())).isEmpty();
        assertThat(SensitivePurges.plan(d(30), END, false, List.of())).isEmpty();
    }

    @Test
    void 삭제면_지우는_날_7일_전부터_안내하고_그날_지운다() {
        assertThat(SensitivePurges.plan(d(3), END, true, List.of())).isEmpty();
        assertThat(SensitivePurges.plan(d(4), END, true, List.of())).containsExactly(new Step(Kind.NOTICE, END, d(11)));
        List<Row> noticed = List.of(new Row(END, SensitivePurges.NOTICED, d(11)));
        assertThat(SensitivePurges.plan(d(10), END, true, noticed)).isEmpty();
        assertThat(SensitivePurges.plan(d(11), END, true, noticed)).containsExactly(new Step(Kind.PURGE, END, d(11)));
        // 배치가 하루 쉬어도 다음 실행에서 지운다
        assertThat(SensitivePurges.plan(d(13), END, true, noticed)).containsExactly(new Step(Kind.PURGE, END, d(11)));
    }

    @Test
    void 이미_지웠으면_다시_돌아도_아무것도_하지_않는다() {
        List<Row> purged = List.of(new Row(END, SensitivePurges.PURGED, d(11)));
        assertThat(SensitivePurges.plan(d(11), END, true, purged)).isEmpty();
        assertThat(SensitivePurges.plan(d(20), END, true, purged)).isEmpty();
    }

    @Test
    void 기간이_끝난_뒤_삭제로_바꾸면_오늘부터_안내_7일을_거친다() {
        assertThat(SensitivePurges.plan(d(20), END, true, List.of())).containsExactly(new Step(Kind.NOTICE, END, d(27)));
        // 지우는 날까지 7일이 안 남았을 때도(3월 8일 → 3월 15일)
        assertThat(SensitivePurges.plan(d(8), END, true, List.of())).containsExactly(new Step(Kind.NOTICE, END, d(15)));
    }

    @Test
    void 안내_중_재구독하거나_기간이_바뀌면_취소한다() {
        List<Row> noticed = List.of(new Row(END, SensitivePurges.NOTICED, d(11)));
        // 다시 켬(꺼진 모듈이 아님)
        assertThat(SensitivePurges.plan(d(11), null, true, noticed)).containsExactly(new Step(Kind.CANCEL, END, d(11)));
        // 재구독 뒤 다시 해지해 마지막 날이 바뀜 → 옛 회차 취소, 새 회차는 7일 전부터 안내
        LocalDate newEnd = d(31);
        assertThat(SensitivePurges.plan(d(11), newEnd, true, noticed)).containsExactly(new Step(Kind.CANCEL, END, d(11)));
    }

    @Test
    void 안내_중_정책이_유지로_바뀌면_취소하고_다시_삭제가_되면_안내를_새로_센다() {
        List<Row> noticed = List.of(new Row(END, SensitivePurges.NOTICED, d(11)));
        assertThat(SensitivePurges.plan(d(11), END, false, noticed)).containsExactly(new Step(Kind.CANCEL, END, d(11)));
        List<Row> cancelled = List.of(new Row(END, SensitivePurges.CANCELLED, d(11)));
        assertThat(SensitivePurges.plan(d(11), END, false, cancelled)).isEmpty();
        assertThat(SensitivePurges.plan(d(12), END, true, cancelled)).containsExactly(new Step(Kind.NOTICE, END, d(19)));
    }

    @Test
    void 건수_문구에는_칸_종류와_건수만_있다() {
        Map<String, Integer> c = new LinkedHashMap<>();
        assertThat(SensitivePurges.countsText(c)).isEqualTo("-");
        c.put("PAY_ACCOUNT", 3);
        assertThat(SensitivePurges.countsText(c)).isEqualTo("PAY_ACCOUNT=3");
    }

    @Test
    void 지우는_칸_목록은_급여_지급_계좌만이고_급여대장_임금_이력은_넣지_않는다() {
        assertThat(SensitiveFields.ALL).extracting(SensitiveFields::table).containsExactly("pay_emp_account", "pay_transfer_account");
        assertThat(SensitiveFields.modules()).containsExactly(TenantModules.PAYROLL);
        assertThat(SensitiveFields.of(TenantModules.ATTENDANCE)).isEmpty();
        // 표 이름은 SQL 에 그대로 들어가므로 식별자 형식만
        assertThat(SensitiveFields.ALL).allMatch(f -> f.table().matches("[a-z_]+"));
    }

    @Test
    void 급여_삭제만_고객사_신청서의_계좌_두_칸을_비우고_건수를_합산한다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SensitivePurges purges = new SensitivePurges(jdbc);
        String scope = " WHERE enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)";
        String clear = "UPDATE form_request SET account_no_enc = NULL, account_key_version = NULL"
                + scope + " AND account_no_enc IS NOT NULL";
        when(jdbc.update("DELETE FROM pay_emp_account" + scope, "A")).thenReturn(1);
        when(jdbc.update(clear, "A")).thenReturn(2);

        purges.purge("A", TenantModules.ATTENDANCE, END, "ops");
        verify(jdbc, never()).update(clear, "A");
        assertThat(purges.purge("A", TenantModules.PAYROLL, END, "ops")).isEqualTo(Map.of("PAY_ACCOUNT", 3));
        verify(jdbc).update(clear, "A");
    }

    @Test
    void V132_감사_동작_CHECK는_OpsAudit_Action과_같다() throws IOException {
        // 감사 동작 CHECK 는 V144(데모 데이터 다시 만들기)가 마지막으로 다시 만들었다
        String sql = new ClassPathResource("db/oracle/V144__ops_demo_data.sql").getContentAsString(StandardCharsets.UTF_8);
        String check = sql.substring(sql.indexOf("ADD CONSTRAINT ck_ops_audit_action"));
        for (String a : Arrays.stream(OpsAudit.Action.values()).map(Enum::name).toList()) {
            assertThat(check).contains("'" + a + "'");
        }
    }
}
