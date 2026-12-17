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
export interface SaveRole { roleName: string; permissions: string[] }

/** 사번별 권한 목록(#253). fromRoles: 이 권한을 준 역할 코드. */
export interface UserPermission { permCode: string; permName: string; fromRoles: string[] }
/** 현재 법인 계정 한 행. 개인정보는 사번·이름·부서까지만. 사원 연결이 없는 계정은 null. roles 는 자동 역할 포함. */
export interface RoleUser {
  loginId: string; empNo: string | null; empName: string | null; deptName: string | null; active: boolean;
  roles: string[]; permissions: UserPermission[];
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
}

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
  const accounts: Omit<RoleUser, 'roles' | 'permissions'>[] = [
    { loginId: 'demo', empNo: 'E0001', empName: '데모 관리자', deptName: '경영지원팀', active: true },
    { loginId: 'hr01', empNo: 'E0002', empName: '가짜 인사', deptName: '인사팀', active: true },
    { loginId: 'admin01', empNo: null, empName: null, deptName: null, active: true },
  ];
  const users = new Set(accounts.map((a) => a.loginId));
  /** 서버 TenantRoleService.row 와 같은 규칙: EMPLOYEE 는 모두에게, 권한은 역할 권한의 합(출처 역할 표 순서). */
  const userRow = (a: (typeof accounts)[number]): RoleUser => {
    const held = new Set(['EMPLOYEE', ...assigned.filter((x) => x.loginId === a.loginId).map((x) => x.roleCode)]);
    const mine = roles.filter((r) => held.has(r.roleCode));
    return {
      ...a,
      roles: mine.map((r) => r.roleCode),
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
      check(req);
      const r = role(`CUSTOM_${String(++seq).padStart(3, '0')}`, req.roleName.trim(), false, true, [...new Set(req.permissions)]);
      roles.push(r);
      return view(r);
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
  };
}

export const tenantRoleApi = import.meta.env.VITE_API === 'mock' ? createMockTenantRoleApi() : httpTenantRoleApi;
