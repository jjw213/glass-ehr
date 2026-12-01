// 운영자(서비스 제공자) 콘솔 API (#176). 고객사 로그인과 따로인 /api/ops 아래를 쓴다.
import { call } from './http';

export type TenantStatus = 'TRIAL' | 'ACTIVE' | 'SUSPENDED' | 'TERMINATED';

export interface OpsTenantRow {
  tenantId: string;
  tenantName: string;
  status: TenantStatus;
  enterCount: number;
  employeeCount: number;
  /** 체험 만료 시각(ISO, TRIAL 일 때만) */
  trialEndsAt: string | null;
}

export interface OpsAuditEntry {
  logId: number;
  opsLoginId: string;
  tenantId: string | null;
  action: string;
  detail: string | null;
  clientIp: string | null;
  occurredAt: string;
}

export interface OpsApi {
  /** 로그인한 운영자. 세션이 없으면 ApiError(401). */
  me(): Promise<{ loginId: string }>;
  login(loginId: string, password: string, totpCode: string): Promise<{ loginId: string }>;
  logout(): Promise<void>;
  tenants(): Promise<OpsTenantRow[]>;
  auditLogs(): Promise<OpsAuditEntry[]>;
}

export const httpOpsApi: OpsApi = {
  me: () => call('GET', '/ops/auth/me'),
  login: (loginId, password, totpCode) => call('POST', '/ops/auth/login', { loginId, password, totpCode }),
  logout: () => call('POST', '/ops/auth/logout'),
  tenants: () => call('GET', '/ops/tenants'),
  auditLogs: () => call('GET', '/ops/audit-logs'),
};

/** 운영자 로그인 입력 검사. 문제가 없으면 null. TOTP 코드는 필수(6자리 숫자). */
export function validateOpsLogin(loginId: string, password: string, totpCode: string): string | null {
  if (!loginId.trim() || !password) return '아이디와 비밀번호를 입력해 주세요';
  if (!/^\d{6}$/.test(totpCode.trim())) return '인증 앱의 6자리 코드를 입력해 주세요';
  return null;
}

/** 지금 주소가 운영자 콘솔(/ops)인지. */
export function isOpsPath(pathname: string): boolean {
  return pathname === '/ops' || pathname.startsWith('/ops/');
}

export const TENANT_STATUS_LABEL: Record<TenantStatus, string> = {
  TRIAL: '무료체험', ACTIVE: '계약 중', SUSPENDED: '일시 정지', TERMINATED: '해지',
};

export const OPS_ACTION_LABEL: Record<string, string> = {
  ACCOUNT_CREATE: '계정 생성', LOGIN_SUCCESS: '로그인', LOGIN_FAIL: '로그인 실패', LOGOUT: '로그아웃',
  TENANT_LIST_VIEW: '고객사 목록 조회', AUDIT_LOG_VIEW: '감사 기록 조회',
};
