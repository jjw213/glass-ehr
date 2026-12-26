/**
 * 시스템관리 > 로그인 계정 API (#444). 백엔드: AppUserAdminController(`/api/admin/app-users`, ROLE_MANAGE + 화면 appUsers).
 * 비밀번호 초기화는 기존 `/api/admin/users/{loginId}/password-reset`(tenantRoles API)을 쓴다.
 */
import { call } from './http';
import { EMPLOYEE_PAGE_SIZE, type EmployeeSearchApi, type EmployeeSearchItem } from './employeeSearch';
import { ApiError } from './types';

export type AccountFilter = 'ALL' | 'NONE' | 'ACTIVE' | 'INACTIVE' | 'LOCKED';
/** SSO = SSO 강제 고객사라 비밀번호 없이 만들었다(회사 계정으로만 로그인). */
export type FirstPasswordMethod = 'MAIL' | 'TEMP' | 'SSO';

export const METHOD_LABEL: Record<FirstPasswordMethod, string> = {
  MAIL: '설정 메일 발송', TEMP: '임시 비밀번호', SSO: '회사 계정(SSO) 로그인',
};

export const FILTER_LABEL: Record<AccountFilter, string> = {
  ALL: '전체', NONE: '계정 없음', ACTIVE: '사용 중', INACTIVE: '사용 중지', LOCKED: '잠김',
};
export const EMP_STATUS_LABEL: Record<string, string> = { ACTIVE: '재직', ON_LEAVE: '휴직', RETIRED: '퇴직' };

/** 목록 한 행. 계정이 없으면 loginId 이하가 null, 사원 없이 만든 계정이면 empId 이하가 null. */
export interface AccountRow {
  empId: number | null; empNo: string | null; empName: string | null; deptName: string | null; empStatus: string | null;
  loginId: string | null; active: boolean | null; locked: boolean | null; lastLoginAt: string | null;
  passwordMustChange: boolean | null; roles: string[];
  /** #445: 입사 때 자동으로 만든 계정, 자동으로 막은 이유(BEFORE_HIRE 입사일 전·RETIRED 퇴직), 담당자 첫 비밀번호 안내 필요. */
  autoCreated?: boolean | null; autoBlock?: string | null; firstPasswordNeeded?: boolean | null;
}

export interface CreateItem { empId: number; loginId?: string }

/** 만든 결과. temporaryPassword 는 TEMP 일 때만 있고 이 응답에서 한 번만 받는다(저장하지 않는다). */
export interface CreatedAccount {
  empId: number; empNo: string; empName: string; loginId: string; method: FirstPasswordMethod; temporaryPassword: string | null;
}

export interface AppUserApi {
  list(filter: AccountFilter, q: string): Promise<AccountRow[]>;
  create(items: CreateItem[]): Promise<CreatedAccount[]>;
  deactivate(loginId: string): Promise<void>;
  activate(loginId: string): Promise<void>;
  unlock(loginId: string): Promise<void>;
}

const userPath = (loginId: string) => `/admin/app-users/${encodeURIComponent(loginId)}`;

export const httpAppUserApi: AppUserApi = {
  list: (filter, q) => {
    const p = new URLSearchParams({ filter });
    if (q.trim()) p.set('q', q.trim());
    return call('GET', `/admin/app-users?${p.toString()}`);
  },
  create: (items) => call('POST', '/admin/app-users', { items }),
  deactivate: (loginId) => call('POST', `${userPath(loginId)}/deactivate`),
  activate: (loginId) => call('POST', `${userPath(loginId)}/activate`),
  unlock: (loginId) => call('POST', `${userPath(loginId)}/unlock`),
};

/** 아이디 검사. 서버 AppUserAdminService 와 같은 규칙(서버도 다시 검사한다). 빈 값이면 사번을 쓴다. */
export function validateLoginId(loginId: string): string | null {
  const v = loginId.trim();
  if (!v) return null;
  if (v.length > 50 || /\s/.test(v)) return '아이디는 공백 없이 1~50자로 입력해 주세요';
  // 관리 API 가 아이디를 경로로 받으므로 서버가 경로에서 거부하는 문자는 만들 때 막는다(서버 AppUserAdminService.pathSafe).
  return /[/\\;%]/.test(v) || v === '.' || v === '..' ? '아이디에는 / \\ ; % 를 쓸 수 없어요' : null;
}

/**
 * 계정 만들기의 사원 선택(EmployeePicker)용 검색. 인사 조회 권한이 필요한 /api/employees/search 대신 계정 관리 API 의
 * "계정 없음" 목록(현재 법인의 퇴직 아닌 사원)에서 찾는다 — 계정 관리 권한만 있어도 고를 수 있고 범위가 만들기 API 와 같다.
 */
export function accountCandidateSearch(api: AppUserApi): EmployeeSearchApi {
  const toItem = (r: AccountRow): EmployeeSearchItem => ({
    empId: r.empId!, empNo: r.empNo ?? '', name: r.empName ?? '', deptId: null, deptName: r.deptName,
    jobGradeCode: null, hireDate: '', retireDate: null,
  });
  return {
    async search({ q = '', page = 0, size = EMPLOYEE_PAGE_SIZE }) {
      const all = (await api.list('NONE', q)).filter((r) => r.empId !== null).map(toItem);
      return { items: all.slice(page * size, (page + 1) * size), total: all.length, page, size };
    },
    async byIds(ids) {
      const want = new Set(ids);
      return (await api.list('ALL', '')).filter((r) => r.empId !== null && want.has(r.empId)).map(toItem);
    },
  };
}

const csvCell = (v: string) => (/[",\r\n]/.test(v) ? `"${v.replace(/"/g, '""')}"` : v);

/** 만든 결과 표(CSV, 엑셀용 BOM). 임시 비밀번호가 들어 있어 한 번만 내려받게 한다. */
export function createdCsv(rows: CreatedAccount[]): string {
  const lines = [['사번', '이름', '아이디', '첫 비밀번호', '임시 비밀번호'].join(',')];
  rows.forEach((r) => lines.push([r.empNo, r.empName, r.loginId, METHOD_LABEL[r.method],
    r.temporaryPassword ?? ''].map(csvCell).join(',')));
  return '﻿' + lines.join('\r\n') + '\r\n';
}

/** 데모 모드·테스트용 메모리 구현. 서버 규칙(아이디 중복, 자기·마지막 그룹 관리자 보호, 다른 법인 사원 404)을 따른다. */
export function createMockAppUserApi(opts: {
  rows?: AccountRow[]; me?: string; emails?: number[]; otherEnterEmpIds?: number[];
} = {}): AppUserApi {
  const me = opts.me ?? 'admin';
  const emails = new Set(opts.emails ?? []);
  const foreign = new Set(opts.otherEnterEmpIds ?? []);
  let rows: AccountRow[] = (opts.rows ?? [
    { empId: 1, empNo: 'E001', empName: '가짜관리자', deptName: '인사팀', empStatus: 'ACTIVE', loginId: 'admin', active: true, locked: false, lastLoginAt: '2026-12-24T09:00:00', passwordMustChange: false, roles: ['GROUP_ADMIN'] },
    { empId: 2, empNo: 'E002', empName: '가짜직원', deptName: '개발팀', empStatus: 'ACTIVE', loginId: null, active: null, locked: null, lastLoginAt: null, passwordMustChange: null, roles: [] },
    { empId: 3, empNo: 'E003', empName: '가짜잠김', deptName: '개발팀', empStatus: 'ACTIVE', loginId: 'E003', active: true, locked: true, lastLoginAt: null, passwordMustChange: true, roles: [] },
  ]).map((r) => ({ ...r }));
  const fail = (status: number, message: string): never => { throw new ApiError(status, message); };
  const find = (loginId: string) => rows.find((r) => r.loginId === loginId) ?? fail(404, '지금 법인에서 그 아이디를 찾을 수 없어요');
  return {
    async list(filter, q) {
      const n = q.trim().toLowerCase();
      return rows.filter((r) => {
        if (filter === 'NONE' && !(r.loginId === null && r.empStatus !== 'RETIRED')) return false;
        if (filter === 'ACTIVE' && r.active !== true) return false;
        if (filter === 'INACTIVE' && r.active !== false) return false;
        if (filter === 'LOCKED' && r.locked !== true) return false;
        return !n || [r.empNo, r.empName, r.loginId].some((v) => v?.toLowerCase().includes(n));
      }).map((r) => ({ ...r }));
    },
    async create(items) {
      if (items.length === 0) fail(400, '계정을 만들 사원을 골라 주세요');
      const next = rows.map((r) => ({ ...r }));
      const out: CreatedAccount[] = [];
      for (const it of items) {
        if (foreign.has(it.empId)) fail(404, '지금 법인에서 그 사원을 찾을 수 없어요');
        const row = next.find((r) => r.empId === it.empId) ?? fail(404, '지금 법인에서 그 사원을 찾을 수 없어요');
        if (row.loginId) fail(409, `${row.empName}(${row.empNo})은 이미 로그인 계정이 있어요`);
        const loginId = it.loginId?.trim() || row.empNo!;
        const invalid = validateLoginId(loginId);
        if (invalid) fail(400, invalid);
        if (next.some((r) => r.loginId === loginId)) fail(409, `이미 쓰는 아이디예요: ${loginId}`);
        const mail = emails.has(it.empId);
        Object.assign(row, { loginId, active: true, locked: false, passwordMustChange: !mail, roles: [] });
        out.push({ empId: row.empId!, empNo: row.empNo!, empName: row.empName!, loginId, method: mail ? 'MAIL' : 'TEMP',
          temporaryPassword: mail ? null : 'Mock-Temp-Pass-1' });
      }
      rows = next;
      return out;
    },
    async deactivate(loginId) {
      if (loginId === me) fail(400, '내 계정은 사용 중지할 수 없어요');
      const r = find(loginId);
      if (r.roles.includes('GROUP_ADMIN') && !rows.some((o) => o !== r && o.active && o.roles.includes('GROUP_ADMIN'))) {
        fail(409, '마지막 그룹 관리자는 사용 중지할 수 없어요. 다른 계정에 먼저 그룹 관리자를 주세요');
      }
      r.active = false;
    },
    async activate(loginId) { find(loginId).active = true; },
    async unlock(loginId) { find(loginId).locked = false; },
  };
}

export const appUserApi: AppUserApi = import.meta.env.VITE_API === 'mock' ? createMockAppUserApi() : httpAppUserApi;
