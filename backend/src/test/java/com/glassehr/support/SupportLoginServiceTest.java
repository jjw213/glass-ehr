package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.auth.AuthUserResolver;
import com.glassehr.support.SupportLoginSessionRepository.NewRow;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/**
 * 지원 전환 시작·재검사(#197, docs/support-login-design.md 1·2장). DB 없이 저장소·사용자 조회를 가짜로 둔다.
 * 다른 고객사·더 높은(같은) 권한·사유 없음 거부와 만료 후 자동 종료를 본다.
 */
class SupportLoginServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 3, 10, 0);
    private static final String IP = "127.0.0.1";

    private AuthUserResolver resolver;
    private SupportLoginSessionRepository sessions;
    private EmployeeRepository employees;
    private SupportLoginNotifier notifier;

    /** 관리자: 지원 전환 + 전체 조회 + 사원 수정. */
    private final AuthUser actor = user("T001", "boss", 1L, Set.of("HR"),
            EnumSet.of(Permission.USER_SUPPORT_LOGIN, Permission.EMP_READ_ALL, Permission.EMP_WRITE));
    /** 일반 사원: 본인 조회만. */
    private final AuthUser emp = user("T001", "emp1", 5L, Set.of("EMPLOYEE"), EnumSet.of(Permission.EMP_READ_SELF));

    private static AuthUser user(String tenant, String loginId, Long empId, Set<String> roles, Set<Permission> perms) {
        return new AuthUser(tenant, "C001", "C001", loginId, empId, roles, perms, Set.of(), IP);
    }

    private SupportLoginService service(LocalDateTime now) {
        Clock clock = Clock.fixed(now.atZone(SEOUL).toInstant(), SEOUL);
        return new SupportLoginService(resolver, sessions, employees, notifier, 30, clock);
    }

    private static Employee employee(String name) {
        Employee e = mock(Employee.class);
        when(e.getName()).thenReturn(name);
        when(e.getEmpStatus()).thenReturn("ACTIVE");
        return e;
    }

    @BeforeEach
    void setUp() {
        resolver = mock(AuthUserResolver.class);
        sessions = mock(SupportLoginSessionRepository.class);
        employees = mock(EmployeeRepository.class);
        notifier = mock(SupportLoginNotifier.class);
        when(resolver.resolve(eq("C001"), anyString(), eq("C001"), anyString())).thenReturn(Optional.empty());
        when(resolver.resolve("C001", "emp1", "C001", IP)).thenReturn(Optional.of(emp));
        Employee boss = employee("관리자예시");
        Employee emp1 = employee("사원예시");
        when(employees.findByEnterCdAndEmpId("C001", 1L)).thenReturn(Optional.of(boss));
        when(employees.findByEnterCdAndEmpId("C001", 5L)).thenReturn(Optional.of(emp1));
        when(sessions.insert(any())).thenReturn(77L);
    }

    @Test
    void 낮은_권한_같은_고객사_사용자로_사유와_함께_시작하면_30분_뒤_만료() {
        SupportLoginService.Started s = service(T0).start(actor, "emp1", "  급여명세서 화면 문의 확인  ", IP);

        assertThat(s.supportId()).isEqualTo(77L);
        assertThat(s.subjectName()).isEqualTo("사원예시");
        assertThat(s.expiresAt()).isEqualTo(T0.plusMinutes(30));
        ArgumentCaptor<NewRow> row = ArgumentCaptor.forClass(NewRow.class);
        verify(sessions).insert(row.capture());
        // 기록에는 관리자·대상자 둘 다 남긴다
        assertThat(row.getValue().actorLoginId()).isEqualTo("boss");
        assertThat(row.getValue().subjectLoginId()).isEqualTo("emp1");
        assertThat(row.getValue().reason()).isEqualTo("급여명세서 화면 문의 확인");
    }

    @Test
    void 사유가_없거나_짧으면_400() {
        for (String reason : new String[] {null, "", "   ", "확인"}) {
            assertThatThrownBy(() -> service(T0).start(actor, "emp1", reason, IP))
                    .isInstanceOf(SupportLoginException.class)
                    .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(sessions, never()).insert(any());
    }

    @Test
    void 다른_고객사_사용자는_없는_사용자와_같은_404() {
        // 같은 법인 코드로 찾았더라도 고객사가 다르면 숨긴다
        when(resolver.resolve("C001", "far1", "C001", IP))
                .thenReturn(Optional.of(user("T002", "far1", 9L, Set.of("EMPLOYEE"), EnumSet.of(Permission.EMP_READ_SELF))));
        for (String target : new String[] {"far1", "nobody"}) {
            assertThatThrownBy(() -> service(T0).start(actor, target, "근태 화면 문의 확인", IP))
                    .isInstanceOf(SupportLoginException.class)
                    .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.NOT_FOUND));
        }
        verify(sessions, never()).insert(any());
    }

    @Test
    void 더_높거나_같은_권한_관리자_역할_대상은_403() {
        AuthUser higher = user("T001", "hi1", 6L, Set.of("HR"), EnumSet.of(Permission.USER_SUPPORT_LOGIN,
                Permission.EMP_READ_ALL, Permission.EMP_WRITE, Permission.EMP_EXPORT));
        AuthUser same = user("T001", "same1", 7L, Set.of("HR"), EnumSet.of(Permission.EMP_READ_ALL, Permission.EMP_WRITE,
                Permission.USER_SUPPORT_LOGIN));
        AuthUser sideways = user("T001", "side1", 8L, Set.of("PAYROLL"), EnumSet.of(Permission.EMP_EXPORT));
        AuthUser admin = user("T001", "adm1", 10L, Set.of("ADMIN"), EnumSet.of(Permission.EMP_READ_SELF));
        for (AuthUser target : new AuthUser[] {higher, same, sideways, admin}) {
            when(resolver.resolve("C001", target.loginId(), "C001", IP)).thenReturn(Optional.of(target));
            Employee targetEmp = employee("예시");
            when(employees.findByEnterCdAndEmpId("C001", target.empId())).thenReturn(Optional.of(targetEmp));
            assertThatThrownBy(() -> service(T0).start(actor, target.loginId(), "근태 화면 문의 확인", IP))
                    .as(target.loginId())
                    .isInstanceOf(SupportLoginException.class)
                    .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        verify(sessions, never()).insert(any());
    }

    @Test
    void 전환_권한이_없으면_403_이미_전환_중이면_409() {
        AuthUser noPerm = user("T001", "hr2", 2L, Set.of("HR"), EnumSet.of(Permission.EMP_READ_ALL, Permission.EMP_WRITE));
        assertThatThrownBy(() -> service(T0).start(noPerm, "emp1", "근태 화면 문의 확인", IP))
                .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.FORBIDDEN));
        AuthUser inSupport = emp.withSupport(new com.glassehr.auth.SupportContext(1, "boss", 1L, "관리자예시", "사원예시",
                T0.plusMinutes(30)));
        assertThatThrownBy(() -> service(T0).start(inSupport, "emp1", "근태 화면 문의 확인", IP))
                .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.CONFLICT));
    }

    private Row openRow(LocalDateTime expires) {
        return new Row(77L, "T001", "C001", "boss", "C001", 1L, "관리자예시", "emp1", 5L, "사원예시", "근태 화면 문의 확인",
                T0, expires, null, null);
    }

    @Test
    void 만료_전에는_대상자로_바뀌고_남은_시간을_준다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        Optional<AuthUser> s = service(T0.plusMinutes(10)).subjectFor(actor, 77L, IP);

        assertThat(s).isPresent();
        assertThat(s.get().loginId()).isEqualTo("emp1");
        assertThat(s.get().permissions()).containsExactly(Permission.EMP_READ_SELF);
        assertThat(s.get().support().actorLoginId()).isEqualTo("boss");
        assertThat(s.get().support().status("emp1", T0.plusMinutes(10)).remainingSeconds()).isEqualTo(20 * 60);
        verify(sessions, never()).end(anyString(), any(Long.class), anyString(), any());
    }

    @Test
    void 만료_시각이_되면_다음_요청에서_EXPIRED로_끝내고_관리자로_돌아간다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        LocalDateTime at = T0.plusMinutes(30);

        assertThat(service(at).subjectFor(actor, 77L, IP)).isEmpty();
        verify(sessions).end("C001", 77L, SupportLoginService.END_EXPIRED, at);
    }

    @Test
    void 전환_중_대상자_권한이_올라가면_ROLE_CHANGED로_끝낸다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        when(resolver.resolve("C001", "emp1", "C001", IP)).thenReturn(Optional.of(user("T001", "emp1", 5L, Set.of("ADMIN"),
                EnumSet.of(Permission.EMP_READ_SELF))));
        LocalDateTime at = T0.plusMinutes(5);

        assertThat(service(at).subjectFor(actor, 77L, IP)).isEmpty();
        verify(sessions).end("C001", 77L, SupportLoginService.END_ROLE_CHANGED, at);
    }

    @Test
    void 다른_관리자의_전환_표시는_쓰지도_끝내지도_않는다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        AuthUser otherAdmin = user("T001", "boss2", 3L, Set.of("HR"), actor.permissions());

        assertThat(service(T0).subjectFor(otherAdmin, 77L, IP)).isEmpty();
        verify(sessions, never()).end(anyString(), any(Long.class), anyString(), any());
    }

    @Test
    void 운영값_분은_1_이상() {
        assertThatThrownBy(() -> new SupportLoginService(resolver, sessions, employees, notifier, 0,
                Clock.fixed(Instant.EPOCH, SEOUL))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 시작하면_같은_흐름에서_시작_알림을_넣는다() {
        Row row = openRow(T0.plusMinutes(30));
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(row));
        service(T0).start(actor, "emp1", "근태 화면 문의 확인", IP);
        verify(notifier).notifyStart(row);
    }

    @Test
    void 종료는_이번에_끝냈을_때만_종료_알림_한_번() {
        when(sessions.end("C001", 77L, SupportLoginService.END_MANUAL, T0)).thenReturn(true, false);
        SupportLoginService s = service(T0);
        s.end("C001", 77L, SupportLoginService.END_MANUAL);
        s.end("C001", 77L, SupportLoginService.END_MANUAL);
        // 트랜잭션 밖(단위 테스트)이라 바로 부른다. 두 번째 종료는 이미 끝난 행이라 알리지 않는다.
        verify(notifier, times(1)).notifyEnd("C001", 77L);
    }

    @Test
    void 만료_종료도_알림_한_번_알림_실패는_종료를_되돌리지_않는다() {
        when(sessions.end("C001", 77L, SupportLoginService.END_EXPIRED, T0.plusMinutes(31))).thenReturn(true);
        when(notifier.notifyEnd("C001", 77L)).thenThrow(new IllegalStateException("방 생성 실패"));
        assertThat(service(T0.plusMinutes(31)).expire("C001", 77L)).isTrue();
        verify(notifier, times(1)).notifyEnd("C001", 77L);
    }
}
