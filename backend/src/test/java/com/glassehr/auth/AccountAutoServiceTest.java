package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.menu.MenuChangeLog;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

/**
 * 입사 시 계정 자동 만들기·퇴직 시 자동 막기(#445): 설정 켬/끔, 미래 입사일(입사일에 사용), 이미 계정 있음, 아이디 규칙·중복,
 * 퇴직(재직상태가 퇴직일 다음 날 RETIRED 가 된 뒤) 사용 중지·세션 종료, 수동 처리 설정, 복직·재입사 다시 사용, 관리자 결정 유지.
 * DB 는 가짜 JdbcTemplate(SQL 종류별 응답)로 대신한다. 실DB 흐름은 AccountAutoOracleTest.
 */
class AccountAutoServiceTest {

    private static final String ENT = "C001";
    private static final long EMP = 7L;
    private static final long HR = 3L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final EnterSettingService settings = mock(EnterSettingService.class);
    private final PasswordResetService resets = mock(PasswordResetService.class);
    private final PasswordResetMailer mailer = mock(PasswordResetMailer.class);
    private final MessageRepository messages = mock(MessageRepository.class);
    private final MenuChangeLog changes = mock(MenuChangeLog.class);
    private final TenantRoleService roles = mock(TenantRoleService.class);
    @SuppressWarnings("unchecked")
    private final FindByIndexNameSessionRepository<Session> sessionRepo = mock(FindByIndexNameSessionRepository.class);

    /** 가짜 사원·계정 상태. */
    private String empStatus = "ACTIVE";
    private LocalDate hireDate = TODAY;
    private String workEmail;
    private String loginId;
    private boolean active;
    private String block;
    private boolean keep;
    private LocalDate retireDate;
    private boolean notice;
    private final List<String> inserted = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private AccountAutoService service(LocalDate today) {
        ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn((FindByIndexNameSessionRepository) sessionRepo);
        ObjectProvider<TenantRoleService> roleProvider = mock(ObjectProvider.class);
        when(roleProvider.getObject()).thenReturn(roles);
        return new AccountAutoService(jdbc, users, settings, resets, mailer, messages, changes, roleProvider, provider,
                Clock.fixed(today.atStartOfDay(ZoneId.of("Asia/Seoul")).plusHours(1).toInstant(), ZoneId.of("Asia/Seoul")));
    }

    private void setting(EnterSettingKey key, int value) {
        when(settings.valueToday(ENT, key)).thenReturn(value);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws SQLException {
        setting(EnterSettingKey.HR_ACCOUNT_AUTO_CREATE, 1);
        setting(EnterSettingKey.HR_ACCOUNT_LOGIN_ID_RULE, 0);
        setting(EnterSettingKey.HR_ACCOUNT_RETIRE_ACTION, 0);
        when(resets.passwordAllowed(any(), anyString(), anyString())).thenReturn(true);
        when(resets.setupMail(any(), anyString(), anyString(), anyLong())).thenReturn(Optional.empty());
        when(users.find(anyString(), anyString())).thenReturn(Optional.empty());
        when(users.findActiveEmpIdsWithRole(ENT, AuthUser.ROLE_HR)).thenReturn(List.of(HR));
        when(messages.findOrCreateDirectThread(ENT, HR, EMP)).thenReturn(99L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            RowMapper<Object> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            if (sql.contains("FROM employee")) {
                when(rs.getLong(1)).thenReturn(EMP);
                when(rs.getString(2)).thenReturn("S01-2612-001");
                when(rs.getString(3)).thenReturn("예시사원");
                when(rs.getString(4)).thenReturn(empStatus);
                when(rs.getDate(5)).thenReturn(Date.valueOf(hireDate));
                when(rs.getString(6)).thenReturn(workEmail);
                when(rs.getDate(7)).thenReturn(retireDate == null ? null : Date.valueOf(retireDate));
            } else if (sql.contains("FROM app_user")) {
                if (loginId == null) {
                    return List.of();
                }
                when(rs.getString(1)).thenReturn(loginId);
                when(rs.getString(2)).thenReturn(active ? "Y" : "N");
                when(rs.getString(3)).thenReturn(block);
                when(rs.getString(4)).thenReturn(keep ? "Y" : "N");
            } else if (sql.contains("FROM enter_company")) {
                when(rs.getString(1)).thenReturn("T001");
            } else {
                return List.of();
            }
            return List.of(mapper.mapRow(rs, 0));
        });
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            Object[] args = inv.getRawArguments().length > 1 ? (Object[]) inv.getRawArguments()[1] : new Object[0];
            if (sql.startsWith("INSERT INTO app_user")) {
                loginId = (String) args[1];
                active = "Y".equals(args[3]);
                block = (String) args[4];
                inserted.add(loginId);
            } else if (sql.startsWith("UPDATE app_user SET active_yn")) {
                active = "Y".equals(args[0]);
                block = (String) args[1];
            } else if (sql.startsWith("UPDATE app_user SET retire_keep_yn = 'N'")) {
                keep = false;
            } else if (sql.contains("first_pw_notice_yn = 'Y'")) {
                notice = true;
            }
            return 1;
        });
    }

    @Test
    void 설정이_꺼져_있으면_만들지_않는다() {
        setting(EnterSettingKey.HR_ACCOUNT_AUTO_CREATE, 0);
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.OFF);
        assertThat(inserted).isEmpty();
    }

    @Test
    void 설정이_켜져_있으면_사번_아이디로_사용_중_계정을_만들고_메일이_없으면_담당자에게_첫_비밀번호_안내를_알린다() {
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.CREATED);
        assertThat(inserted).containsExactly("S01-2612-001");
        assertThat(active).isTrue();
        assertThat(block).isNull();
        assertThat(notice).isTrue();
        verify(messages).insertSystemMessage(eq(ENT), eq(99L), eq(EMP),
                org.mockito.ArgumentMatchers.contains("[첫 비밀번호 안내 필요]"), any(), eq("ACCOUNT_NOTICE"), eq(EMP));
        verify(changes).record(any(), eq(MenuChangeLog.APP_USER), eq("S01-2612-001"), any(), any());
    }

    @Test
    void 메일을_보낼_수_있으면_설정_링크_메일만_보내고_담당자_알림은_없다() {
        PasswordResetMailer.Mail mail = new PasswordResetMailer.Mail("a@example.invalid", "T", "E", "link", 30, true);
        when(resets.setupMail("T001", ENT, "S01-2612-001", EMP)).thenReturn(Optional.of(mail));
        service(TODAY).onHired(ENT, EMP);
        verify(mailer).sendAsync(mail);
        assertThat(notice).isFalse();
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(),
                anyString(), anyLong());
    }

    @Test
    void 입사일이_미래면_사용_안_함으로_만들고_입사일에_사용으로_바꾼다() {
        hireDate = TODAY.plusDays(10);
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.CREATED_BEFORE_HIRE);
        assertThat(active).isFalse();
        assertThat(block).isEqualTo(AccountAutoService.BEFORE_HIRE);
        assertThat(notice).isFalse(); // 첫 비밀번호 안내는 입사일에

        assertThat(service(TODAY.plusDays(9)).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isFalse();

        assertThat(service(hireDate).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isTrue();
        assertThat(block).isNull();
        assertThat(notice).isTrue();
    }

    @Test
    void 이미_계정이_있으면_건너뛴다() {
        loginId = "manual1";
        active = true;
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.EXISTS);
        assertThat(inserted).isEmpty();
    }

    @Test
    void 아이디_규칙이_이메일이면_앞부분을_쓰고_이미_쓰는_아이디면_만들지_않고_담당자에게_알린다() {
        setting(EnterSettingKey.HR_ACCOUNT_LOGIN_ID_RULE, 1);
        workEmail = "hong.gd@example.invalid";
        when(users.find(ENT, "hong.gd")).thenReturn(Optional.of(new AppUser(ENT, "hong.gd", 1L, true, java.util.Set.of())));
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.LOGIN_ID_TAKEN);
        assertThat(inserted).isEmpty();
        verify(messages).insertSystemMessage(eq(ENT), eq(99L), eq(EMP),
                org.mockito.ArgumentMatchers.contains("자동 만들기 못 함"), any(), eq("ACCOUNT_NOTICE"), eq(EMP));

        when(users.find(ENT, "hong.gd")).thenReturn(Optional.empty());
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.CREATED);
        assertThat(inserted).containsExactly("hong.gd");
    }

    @Test
    void 퇴직자는_만들지_않는다() {
        empStatus = "RETIRED";
        assertThat(service(TODAY).onHired(ENT, EMP)).isEqualTo(AccountAutoService.Outcome.RETIRED_EMP);
        assertThat(inserted).isEmpty();
    }

    @Test
    void 퇴직_상태가_되면_사용_중지하고_세션을_끊는다() {
        loginId = "S01-2612-001";
        active = true;
        // 퇴직일 당일은 재직(AppointmentHistory) — 계정 그대로
        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isTrue();

        // 퇴직일 다음 날 매일 반영이 재직상태를 RETIRED 로 바꾼 뒤
        empStatus = "RETIRED";
        when(sessionRepo.findByPrincipalName(ENT + ":S01-2612-001")).thenReturn(Map.of("s1", mock(Session.class)));
        assertThat(service(TODAY.plusDays(1)).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isFalse();
        assertThat(block).isEqualTo(AccountAutoService.RETIRED);
        verify(sessionRepo).deleteById("s1");
    }

    @Test
    void 퇴직_발령일_당일에는_막지_않고_다음_날_막는다() {
        loginId = "S01-2612-001";
        active = true;
        empStatus = "RETIRED"; // 퇴직 발령은 발령일부터 RETIRED(AppointmentHistory.stateOn)
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("FROM hr_appointment"), eq(Integer.class),
                eq(ENT), eq(EMP), eq(Date.valueOf(TODAY)))).thenReturn(1);
        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isTrue();
        verify(sessionRepo, never()).deleteById(anyString());

        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("FROM hr_appointment"), eq(Integer.class),
                eq(ENT), eq(EMP), eq(Date.valueOf(TODAY.plusDays(1))))).thenReturn(0);
        assertThat(service(TODAY.plusDays(1)).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isFalse();
        assertThat(block).isEqualTo(AccountAutoService.RETIRED);
    }

    @Test
    void 퇴직_처리_설정이_수동이면_계정을_그대로_둔다() {
        setting(EnterSettingKey.HR_ACCOUNT_RETIRE_ACTION, 1);
        loginId = "S01-2612-001";
        active = true;
        empStatus = "RETIRED";
        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isTrue();
        verify(sessionRepo, never()).deleteById(anyString());
    }

    @Test
    void 퇴직으로_막힌_계정은_복직_재입사로_재직이_되면_다시_사용한다() {
        loginId = "S01-2612-001";
        active = false;
        block = AccountAutoService.RETIRED;
        empStatus = "ACTIVE";
        assertThat(service(TODAY).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isTrue();
        assertThat(block).isNull();
    }

    @Test
    void 관리자가_직접_사용_중지한_계정은_재직이어도_건드리지_않는다() {
        loginId = "S01-2612-001";
        active = false;
        block = null;
        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isFalse();
    }

    @Test
    void 발령_없이_퇴직_처리_화면에서_퇴직일만_기록해도_다음_날_막는다() {
        // 확정 발령 이력이 있으면 재직상태는 ACTIVE 로 남고 퇴직일만 기록된다(RetirementService → EmployeeService.retire).
        loginId = "S01-2612-001";
        active = true;
        empStatus = "ACTIVE";
        retireDate = TODAY;
        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse(); // 퇴직일 당일은 재직
        assertThat(active).isTrue();

        when(sessionRepo.findByPrincipalName(ENT + ":S01-2612-001")).thenReturn(Map.of("s1", mock(Session.class)));
        assertThat(service(TODAY.plusDays(1)).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isFalse();
        assertThat(block).isEqualTo(AccountAutoService.RETIRED);
        verify(sessionRepo).deleteById("s1");
        // 막힌 뒤 재직상태가 ACTIVE 여도 다시 켜지 않는다.
        assertThat(service(TODAY.plusDays(2)).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isFalse();
    }

    @Test
    void 마지막_그룹_관리자는_퇴직해도_자동으로_막지_않고_한_번_안내한다() {
        // 계정 사용 중지·역할 회수와 같은 규칙(TenantRoleService.otherActiveGroupAdmins)으로 고객사 잠금을 지킨다(#445 리뷰).
        loginId = "S01-2612-001";
        active = true;
        empStatus = "RETIRED";
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("FROM app_user_role"), eq(Integer.class),
                any(Object[].class))).thenReturn(1);
        when(roles.otherActiveGroupAdmins("T001", ENT, "S01-2612-001")).thenReturn(0);

        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isTrue();
        verify(roles).lockTenant("T001");
        verify(sessionRepo, never()).deleteById(anyString());
        verify(messages).insertSystemMessage(eq(ENT), eq(99L), eq(EMP),
                org.mockito.ArgumentMatchers.startsWith(AccountAutoService.LAST_ADMIN_PREFIX), any(),
                eq(AccountAutoService.MSG_KIND), eq(EMP));

        // 이미 안내했으면 매일 반영이 되풀이하지 않는다.
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("FROM msg_message"), eq(Integer.class),
                any(Object[].class))).thenReturn(1);
        assertThat(service(TODAY.plusDays(1)).reconcile(ENT, EMP)).isFalse();
        verify(messages, org.mockito.Mockito.times(1)).insertSystemMessage(anyString(), anyLong(), anyLong(),
                anyString(), any(), anyString(), anyLong());

        // 다른 사용 중 그룹 관리자가 생기면 막는다.
        when(roles.otherActiveGroupAdmins("T001", ENT, "S01-2612-001")).thenReturn(1);
        assertThat(service(TODAY.plusDays(2)).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isFalse();
    }

    @Test
    void 관리자가_퇴직으로_막힌_계정을_다시_사용하면_다시_막지_않는다() {
        AppUser u = new AppUser(ENT, "S01-2612-001", EMP, false, java.util.Set.of());
        org.springframework.test.util.ReflectionTestUtils.setField(u, "autoBlockCode", AccountAutoService.RETIRED);
        u.setActive(true);
        assertThat(u.isRetireKeep()).isTrue();
        assertThat(u.getAutoBlockCode()).isNull();

        loginId = "S01-2612-001";
        active = true;
        keep = true;
        empStatus = "RETIRED";
        assertThat(service(TODAY).reconcile(ENT, EMP)).isFalse();
        assertThat(active).isTrue();
        verify(sessionRepo, never()).deleteById(anyString());
    }

    @Test
    void 관리자가_막히지_않은_계정을_다시_사용하면_퇴직_자동_막기에서_빼지_않는다() {
        AppUser u = new AppUser(ENT, "S01-2612-001", EMP, false, java.util.Set.of());
        u.setActive(true);
        assertThat(u.isRetireKeep()).isFalse();
    }

    @Test
    void 다시_재직이_되면_관리자_유지_표시를_지워_다음_퇴직에는_막는다() {
        loginId = "S01-2612-001";
        active = true;
        keep = true;
        empStatus = "ACTIVE";
        service(TODAY).reconcile(ENT, EMP);
        assertThat(keep).isFalse();

        empStatus = "RETIRED";
        assertThat(service(TODAY.plusDays(1)).reconcile(ENT, EMP)).isTrue();
        assertThat(active).isFalse();
    }

    @Test
    void 아이디로_쓸_수_없는_값은_거른다() {
        AccountAutoService s = service(TODAY);
        setting(EnterSettingKey.HR_ACCOUNT_LOGIN_ID_RULE, 1);
        assertThat(s.loginId(ENT, new AccountAutoService.Emp(EMP, "S01-2612-001", "가", "ACTIVE", TODAY, "a/b@x.invalid",
                null))).isNull();
        assertThat(s.loginId(ENT, new AccountAutoService.Emp(EMP, "S01-2612-001", "가", "ACTIVE", TODAY, null, null)))
                .isEqualTo("S01-2612-001");
    }
}
