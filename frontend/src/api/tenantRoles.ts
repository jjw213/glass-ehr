/**
 * 고객사 역할·권한 API (#180). 백엔드: TenantRoleController (권한 ROLE_MANAGE — 그룹 관리자).
 * 고객사는 세션의 현재 고객사(요청에 넣지 않는다). 권한 목록은 서버 고정이고 고객사는 역할을 만들고 권한을 고른다.
 */
import { call } from './http';
import { ApiError } from './types';

/** userCount: 이 역할을 받은 계정 수(고객사 전체 법인). 자동으로 붙는 역할(computed)은 null. */
export interface TenantRole {
  roleCode: string; roleName: string; builtin: boolean; permEditable: boolean; computed: boolean;
  permissions: string[]; userCount: number | null;
}
export interface PermissionOption { permCode: string; permName: string }
export interface TenantRoles { roles: TenantRole[]; permissions: PermissionOption[] }
export interface RoleMember { enterCd: string; enterName: string; loginId: string; active: boolean }
/** copyFrom: 원본 역할 코드(추가 때만) — 원본의 화면 권한(모든 법인)을 복사한다(#251). */
export interface SaveRole { roleName: string; permissions: string[]; copyFrom?: string }

/** 기존 권한 검사가 남은 작업 권한. 복사 시 원본 값을 유지하고 추가·수정 시 선택한다. */
export const WORK_PERMS: readonly string[] = ['EMP_WRITE', 'ORG_WRITE', 'CODE_WRITE'];

/** 역할 × 화면 한 칸(#251). 저장·삭제는 조회를 포함한다. */
export interface ScreenPerm { screenId: string; view: boolean; write: boolean; delete: boolean }
export interface ScreenInfo { screenId: string; label: string; moduleEnabled: boolean; hidden: boolean }
export interface ScreenGroup { name: string; screens: ScreenInfo[] }
/** roles: 역할 코드 → 조회가 있는 화면 칸(고정 권한 미포함). alwaysView·groupAdminAlways: 잠금 방지 고정 칸(설계 5.2). */
export interface ScreenPermTable {
  groups: ScreenGroup[]; roles: Record<string, ScreenPerm[]>; alwaysView: string[]; groupAdminAlways: string[];
}
/** changed: 바뀐 칸 수, affectedUsers: 지금 법인에서 이 역할을 가진 계정 수. */
export interface SaveScreenPermsResult { roleCode: string; perms: ScreenPerm[]; changed: number; affectedUsers: number }
/** 사번별 화면 권한 한 줄. fromRoles 가 비면 모든 사용자 고정 권한(홈·설정). */
export interface UserScreen { screenId: string; label: string; view: boolean; write: boolean; delete: boolean; fromRoles: string[] }

export const LOCK_GROUP_ADMIN = '그룹 관리자의 메뉴 관리·역할·권한 화면 권한은 뺄 수 없어요(관리 화면 잠금 방지)';
export const LOCK_ALWAYS_VIEW = '홈·설정 화면 조회는 모든 역할에 있어야 해요';

export type ScreenAct = 'view' | 'write' | 'delete';

/** 잠금 방지로 바꿀 수 없는 칸인가(서버 RoleScreenPermService.normalize 와 같은 규칙). */
export function lockedCell(table: Pick<ScreenPermTable, 'alwaysView' | 'groupAdminAlways'>, roleCode: string, screenId: string, act: ScreenAct): string | null {
  if (roleCode === 'GROUP_ADMIN' && table.groupAdminAlways.includes(screenId)) return LOCK_GROUP_ADMIN;
  if (act === 'view' && table.alwaysView.includes(screenId)) return LOCK_ALWAYS_VIEW;
  return null;
}

/** 저장·삭제가 켜지면 조회도 켜고, 전부 꺼진 칸은 뺀다. */
export function normalizePerm(p: ScreenPerm): ScreenPerm | null {
  const view = p.view || p.write || p.delete;
  return view ? { screenId: p.screenId, view, write: p.write, delete: p.delete } : null;
}

/** 사번별 권한 목록(#253). fromRoles: 이 권한을 준 역할 코드. */
export interface UserPermission { permCode: string; permName: string; fromRoles: string[] }
/** 현재 법인 계정 한 행. 개인정보는 사번·이름·부서까지만. 사원 연결이 없는 계정은 null. roles 는 자동 역할 포함. */
export interface RoleUser {
  loginId: string; empNo: string | null; empName: string | null; deptName: string | null; active: boolean;
  roles: string[]; permissions: UserPermission[]; screens: UserScreen[];
}
export interface RoleUserPage { rows: RoleUser[]; total: number; page: number; size: number }
export type RoleUserSort = 'empNo' | 'name' | 'permCount';
export interface RoleUserQuery { q?: string; role?: string; perm?: string; sort?: RoleUserSort; desc?: boolean; page?: number; size?: number }

export interface TenantRoleApi {
  users(query: RoleUserQuery): Promise<RoleUserPage>;
  list(): Promise<TenantRoles>;
  create(req: SaveRole): Promise<TenantRole>;
  update(roleCode: string, req: SaveRole): Promise<TenantRole>;
  remove(roleCode: string): Promise<void>;
  members(roleCode: string): Promise<RoleMember[]>;
  addMember(roleCode: string, loginId: string): Promise<RoleMember[]>;
  removeMember(roleCode: string, loginId: string): Promise<RoleMember[]>;
  screenPerms(): Promise<ScreenPermTable>;
  saveScreenPerms(roleCode: string, perms: ScreenPerm[]): Promise<SaveScreenPermsResult>;
  /** 관리자 비밀번호 초기화(#256, POST /api/admin/users/{loginId}/password-reset). 임시 비밀번호는 이 응답에서 한 번만 받는다 */
  resetPassword(loginId: string): Promise<PasswordResetResult>;
}

/** 초기화 결과. temporaryPassword 는 화면에 한 번 보여 주고 저장하지 않는다. */
export interface PasswordResetResult { loginId: string; temporaryPassword: string }

const path = (code: string) => `/admin/roles/${encodeURIComponent(code)}`;

export const httpTenantRoleApi: TenantRoleApi = {
  list: () => call('GET', '/admin/roles'),
  users: (query) => {
    const p = new URLSearchParams();
    for (const [k, v] of Object.entries(query)) {
      if (v !== undefined && v !== '' && v !== false) p.set(k, String(v));
    }
    const qs = p.toString();
    return call('GET', `/admin/roles/users${qs ? `?${qs}` : ''}`);
  },
  create: (req) => call('POST', '/admin/roles', req),
  update: (code, req) => call('PUT', path(code), req),
  remove: (code) => call('DELETE', path(code)),
  members: (code) => call('GET', `${path(code)}/members`),
  addMember: (code, loginId) => call('POST', `${path(code)}/members`, { loginId }),
  removeMember: (code, loginId) => call('DELETE', `${path(code)}/members/${encodeURIComponent(loginId)}`),
  screenPerms: () => call('GET', '/admin/roles/screen-perms'),
  saveScreenPerms: (code, perms) => call('PUT', `${path(code)}/screen-perms`, perms),
  resetPassword: (loginId) => call('POST', `/admin/users/${encodeURIComponent(loginId)}/password-reset`),
};

/** 역할 이름 검사. 백엔드 TenantRoleService.name 과 같은 규칙(서버도 다시 검사한다). */
export function validateRoleName(name: string): string | null {
  const n = name.trim();
  return n.length === 0 || n.length > 50 ? '역할 이름은 1~50자로 입력해 주세요' : null;
}

/** 데모 모드·테스트용 메모리 구현. 서버 규칙(기본 역할 삭제 불가, 사용 중 삭제 불가, 마지막 그룹 관리자)을 따른다. */
export function createMockTenantRoleApi(enterCd = 'C001', enterName = '가짜법인'): TenantRoleApi {
  const permissions: PermissionOption[] = [
    { permCode: 'ENTER_SWITCH', permName: '법인 전환' },
    { permCode: 'ENTER_COMPANY_MANAGE', permName: '법인 관리' },
    { permCode: 'ROLE_MANAGE', permName: '역할·권한 관리' },
    { permCode: 'EMP_READ_ALL', permName: '전체 사원 조회' },
    { permCode: 'EMP_WRITE', permName: '사원 정보 수정' },
  ];
  const role = (roleCode: string, roleName: string, builtin: boolean, permEditable: boolean, perms: string[]) =>
    ({ roleCode, roleName, builtin, permEditable, computed: roleCode === 'EMPLOYEE' || roleCode === 'DEPT_HEAD', permissions: perms });
  const roles = [
    role('GROUP_ADMIN', '그룹 관리자', true, false, ['ENTER_COMPANY_MANAGE', 'ENTER_SWITCH', 'ROLE_MANAGE']),
    role('ADMIN', '관리자', true, true, ['EMP_READ_ALL', 'EMP_WRITE']),
    role('HR', '인사담당자', true, true, ['EMP_READ_ALL', 'EMP_WRITE']),
    role('EMPLOYEE', '직원', true, false, []),
  ];
  const accounts: Omit<RoleUser, 'roles' | 'permissions' | 'screens'>[] = [
    { loginId: 'demo', empNo: 'E0001', empName: '데모 관리자', deptName: '경영지원팀', active: true },
    { loginId: 'hr01', empNo: 'E0002', empName: '가짜 인사', deptName: '인사팀', active: true },
    { loginId: 'admin01', empNo: null, empName: null, deptName: null, active: true },
  ];
  const users = new Set(accounts.map((a) => a.loginId));
  const info = (screenId: string, label: string): ScreenInfo => ({ screenId, label, moduleEnabled: true, hidden: false });
  const groups: ScreenGroup[] = [
    { name: '홈', screens: [info('home', '홈')] },
    { name: '인사', screens: [info('people', '인사정보'), info('org', '조직도')] },
    { name: '시스템관리', screens: [info('codes', '공통코드'), info('tenantRoles', '역할·권한'), info('menus', '메뉴 관리')] },
    { name: '설정', screens: [info('settings', '설정')] },
  ];
  const allScreens = groups.flatMap((g) => g.screens);
  const fixed = { alwaysView: ['home', 'settings'], groupAdminAlways: ['menus', 'tenantRoles'] };
  const P = (screenId: string, edit = false): ScreenPerm => ({ screenId, view: true, write: edit, delete: edit });
  const screenRows: Record<string, ScreenPerm[]> = {
    GROUP_ADMIN: [P('home'), P('people'), P('org'), P('tenantRoles', true), P('menus', true), P('settings')],
    ADMIN: [P('home'), P('people', true), P('org', true), P('codes', true), P('settings')],
    HR: [P('home'), P('people', true), P('org', true), P('codes', true), P('settings')],
    EMPLOYEE: [P('home'), P('people'), P('org'), P('settings')],
  };
  /** 서버 TenantRoleService.userScreens 와 같은 규칙: 역할 행의 합 + 고정 권한, 출처는 조회를 준 역할. */
  const userScreens = (held: string[]): UserScreen[] => allScreens.flatMap((s) => {
    const rows = held.map((code) => ({ code, p: (screenRows[code] ?? []).find((x) => x.screenId === s.screenId) }))
      .filter((x) => x.p !== undefined);
    const from = rows.map((x) => x.code);
    const admin = held.includes('GROUP_ADMIN') && fixed.groupAdminAlways.includes(s.screenId);
    if (admin && !from.includes('GROUP_ADMIN')) from.push('GROUP_ADMIN');
    const view = rows.length > 0 || admin || fixed.alwaysView.includes(s.screenId);
    if (!view) return [];
    return [{
      screenId: s.screenId, label: s.label, view,
      write: admin || rows.some((x) => x.p?.write), delete: admin || rows.some((x) => x.p?.delete), fromRoles: from,
    }];
  });
  /** 서버 TenantRoleService.row 와 같은 규칙: EMPLOYEE 는 모두에게, 권한은 역할 권한의 합(출처 역할 표 순서). */
  const userRow = (a: (typeof accounts)[number]): RoleUser => {
    const held = new Set(['EMPLOYEE', ...assigned.filter((x) => x.loginId === a.loginId).map((x) => x.roleCode)]);
    const mine = roles.filter((r) => held.has(r.roleCode));
    return {
      ...a,
      roles: mine.map((r) => r.roleCode),
      screens: userScreens(mine.map((r) => r.roleCode)),
      permissions: permissions.filter((p) => mine.some((r) => r.permissions.includes(p.permCode)))
        .map((p) => ({ ...p, fromRoles: mine.filter((r) => r.permissions.includes(p.permCode)).map((r) => r.roleCode) })),
    };
  };
  const assigned: { roleCode: string; loginId: string }[] = [
    { roleCode: 'GROUP_ADMIN', loginId: 'demo' }, { roleCode: 'HR', loginId: 'demo' }, { roleCode: 'HR', loginId: 'hr01' },
  ];
  let seq = 0;
  const find = (code: string) => {
    const r = roles.find((x) => x.roleCode === code);
    if (!r) throw new ApiError(404, '역할을 찾을 수 없어요');
    return r;
  };
  const view = (r: (typeof roles)[number]): TenantRole =>
    ({ ...r, permissions: [...r.permissions].sort(), userCount: r.computed ? null : assigned.filter((a) => a.roleCode === r.roleCode).length });
  const members = (code: string): RoleMember[] => assigned.filter((a) => a.roleCode === code)
    .map((a) => ({ enterCd, enterName, loginId: a.loginId, active: true }));
  const check = (req: SaveRole, exceptCode?: string) => {
    const err = validateRoleName(req.roleName);
    if (err) throw new ApiError(400, err);
    if (roles.some((r) => r.roleName === req.roleName.trim() && r.roleCode !== exceptCode)) throw new ApiError(409, '같은 이름의 역할이 이미 있어요');
  };
  return {
    list: async () => ({ roles: roles.map(view), permissions }),
    users: async ({ q = '', role, perm, sort = 'empNo', desc = false, page = 0, size = 50 }) => {
      const needle = q.trim().toLowerCase();
      const has = (v: string | null) => v !== null && v.toLowerCase().includes(needle);
      const key = (r: RoleUser): string | number | null =>
        sort === 'permCount' ? r.permissions.length : sort === 'name' ? r.empName : r.empNo;
      const hit = accounts.map(userRow)
        .filter((r) => !needle || has(r.empName) || has(r.empNo) || has(r.loginId))
        .filter((r) => !role || r.roles.includes(role))
        .filter((r) => !perm || r.permissions.some((p) => p.permCode === perm))
        .sort((a, b) => {
          const x = key(a);
          const y = key(b);
          let c = 0;
          if (x === null || y === null) c = x === y ? 0 : x === null ? 1 : -1;
          else c = typeof x === 'number' && typeof y === 'number' ? x - y : String(x).localeCompare(String(y));
          if (desc && x !== null && y !== null) c = -c;
          return c !== 0 ? c : a.loginId.localeCompare(b.loginId);
        });
      return { rows: hit.slice(page * size, page * size + size), total: hit.length, page, size };
    },
    create: async (req) => {
      const source = req.copyFrom ? roles.find((x) => x.roleCode === req.copyFrom) : undefined;
      if (req.copyFrom && !source) throw new ApiError(404, '복사할 역할을 찾을 수 없어요');
      check(req);
      const r = role(`CUSTOM_${String(++seq).padStart(3, '0')}`, req.roleName.trim(), false, true, [...new Set(req.permissions)]);
      roles.push(r);
      screenRows[r.roleCode] = source ? (screenRows[source.roleCode] ?? []).map((p) => ({ ...p })) : [P('home'), P('settings')];
      return view(r);
    },
    screenPerms: async () => ({
      groups, ...fixed,
      roles: Object.fromEntries(roles.map((r) => [r.roleCode, (screenRows[r.roleCode] ?? []).map((p) => ({ ...p }))])),
    }),
    saveScreenPerms: async (code, perms) => {
      find(code);
      const seen = new Set<string>();
      const next: ScreenPerm[] = [];
      for (const p of perms) {
        if (!allScreens.some((s) => s.screenId === p.screenId)) throw new ApiError(400, `모르는 화면이에요: ${p.screenId}`);
        if (seen.has(p.screenId)) throw new ApiError(400, `같은 화면이 두 번 있어요: ${p.screenId}`);
        seen.add(p.screenId);
        const n = normalizePerm(p);
        if (n) next.push(n);
      }
      const has = (id: string) => next.find((p) => p.screenId === id);
      if (fixed.alwaysView.some((id) => !has(id))) throw new ApiError(400, LOCK_ALWAYS_VIEW);
      if (code === 'GROUP_ADMIN' && fixed.groupAdminAlways.some((id) => { const p = has(id); return !p || !p.write || !p.delete; })) {
        throw new ApiError(400, LOCK_GROUP_ADMIN);
      }
      const before = screenRows[code] ?? [];
      let changed = 0;
      for (const s of allScreens) {
        const b = before.find((p) => p.screenId === s.screenId);
        const a = has(s.screenId);
        for (const k of ['view', 'write', 'delete'] as const) if ((b?.[k] ?? false) !== (a?.[k] ?? false)) changed++;
      }
      screenRows[code] = next;
      const affectedUsers = accounts.map(userRow).filter((u) => u.roles.includes(code)).length;
      return { roleCode: code, perms: next.map((p) => ({ ...p })), changed, affectedUsers };
    },
    update: async (code, req) => {
      const r = find(code);
      check(req, code);
      const same = [...new Set(req.permissions)].sort().join() === [...r.permissions].sort().join();
      if (!same && !r.permEditable) throw new ApiError(409, '이 역할은 권한을 바꿀 수 없어요');
      r.roleName = req.roleName.trim();
      r.permissions = [...new Set(req.permissions)];
      return view(r);
    },
    remove: async (code) => {
      const r = find(code);
      if (r.builtin) throw new ApiError(409, '기본 역할은 지울 수 없어요');
      const used = assigned.filter((a) => a.roleCode === code).length;
      if (used > 0) throw new ApiError(409, `사용 중인 역할이에요(${used}명). 사용처에서 먼저 빼 주세요`);
      roles.splice(roles.indexOf(r), 1);
      delete screenRows[code];
    },
    members: async (code) => { find(code); return members(code); },
    addMember: async (code, loginId) => {
      const r = find(code);
      if (r.computed) throw new ApiError(400, '자동으로 붙는 역할은 직접 주거나 뺄 수 없어요');
      if (!users.has(loginId.trim())) throw new ApiError(404, '지금 법인에서 그 아이디를 찾을 수 없어요');
      if (!assigned.some((a) => a.roleCode === code && a.loginId === loginId.trim())) assigned.push({ roleCode: code, loginId: loginId.trim() });
      return members(code);
    },
    removeMember: async (code, loginId) => {
      const r = find(code);
      if (r.computed) throw new ApiError(400, '자동으로 붙는 역할은 직접 주거나 뺄 수 없어요');
      const i = assigned.findIndex((a) => a.roleCode === code && a.loginId === loginId);
      if (i < 0) throw new ApiError(404, '이 역할을 가진 계정이 아니에요');
      if (code === 'GROUP_ADMIN' && assigned.filter((a) => a.roleCode === code).length === 1) {
        throw new ApiError(409, '마지막 그룹 관리자는 뺄 수 없어요. 다른 계정에 먼저 주세요');
      }
      assigned.splice(i, 1);
      return members(code);
    },
    resetPassword: async (loginId) => {
      if (!users.has(loginId)) throw new ApiError(404, '지금 법인에서 그 아이디를 찾을 수 없어요');
      return { loginId, temporaryPassword: 'Demo-Pass-2345-Kq' };
    },
  };
}

export const tenantRoleApi = import.meta.env.VITE_API === 'mock' ? createMockTenantRoleApi() : httpTenantRoleApi;
