// 운영자(서비스 제공자) 콘솔 API (#176). 고객사 로그인과 따로인 /api/ops 아래를 쓴다.
import { call } from './http';
import { upload } from './employeeImport';
import type { PhotoLimits, PhotoRef, PhotoStyle } from './display';

/** 서비스 기본 로그인 배경(#412). photo=null 이면 등록 안 됨(로그인 화면은 장면). */
export interface OpsLoginBackground { photo: PhotoRef | null; limits: PhotoLimits }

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

/** 고객사 모듈 한 줄 (#177). 필수 모듈은 늘 켜짐. 날짜는 YYYY-MM-DD. */
export interface OpsModuleRow {
  moduleId: string;
  required: boolean;
  enabled: boolean;
  startedAt: string | null;
  endsAt: string | null;
}

/** 고객사 상세 (#177). */
export interface OpsTenantDetail {
  tenantId: string;
  tenantName: string;
  slug: string;
  status: TenantStatus;
  trialEndsAt: string | null;
  createdAt: string | null;
  enters: { enterCd: string; enterName: string; active: boolean; employeeCount: number }[];
  employeeCount: number;
  lastLoginAt: string | null;
  modules: OpsModuleRow[];
  /** 모듈 하위 옵션 (#283). 부모 모듈이 꺼져 있으면 켜져 있어도 쓰지 못한다 */
  options: OpsOptionRow[];
}

/** 모듈 하위 옵션 한 줄 (#283). moduleId = 부모 모듈. 행이 없으면 꺼짐(기간 없음). */
export interface OpsOptionRow {
  optionKey: string;
  moduleId: string;
  enabled: boolean;
  startedAt: string | null;
  endsAt: string | null;
}

/** 모듈 구독 정책 키 (#414). 서버 ModulePolicies 와 같다. 내보내기는 급여 모듈에만 있다. */
export type ModulePolicyKey = 'EXPORT_WITHOUT_PAYROLL' | 'READONLY_DAYS' | 'SENSITIVE_AFTER_READONLY';
/** 값 출처: 초기값(운영자가 아직 안 정함) / 전체 기본값 / 고객사 덮어쓰기. */
export type ModulePolicySource = 'INITIAL' | 'DEFAULT' | 'TENANT';

/** 모듈 구독 정책 한 줄 (#414). tenantValue 는 고객사 화면에서 덮어쓴 값(비우면 null). value·source = 지금 적용되는 값. */
export interface OpsModulePolicy {
  moduleId: string;
  policyKey: ModulePolicyKey;
  defaultValue: string;
  defaultSource: ModulePolicySource;
  tenantValue: string | null;
  value: string;
  source: ModulePolicySource;
}

export const POLICY_LABEL: Record<ModulePolicyKey, string> = {
  EXPORT_WITHOUT_PAYROLL: '급여 미구독 시 급여 연계 자료 내보내기',
  READONLY_DAYS: '해지 후 읽기 전용 기간',
  SENSITIVE_AFTER_READONLY: '읽기 전용 기간 뒤 민감정보(지급 계좌 등)',
};

export const POLICY_SOURCE_LABEL: Record<ModulePolicySource, string> = {
  INITIAL: '초기값', DEFAULT: '기본값', TENANT: '고객사',
};

/** 정책 값을 화면 글자로. */
export function policyValueLabel(key: ModulePolicyKey, value: string): string {
  if (key === 'EXPORT_WITHOUT_PAYROLL') return value === 'Y' ? '허용' : '막음';
  if (key === 'READONLY_DAYS') return `${value}일`;
  return value === 'DELETE' ? '삭제' : '유지';
}

/** 읽기 전용 기간 입력 검사. 서버 ModulePolicies.MAX_READONLY_DAYS 와 같은 상한. 빈 값은 호출하는 쪽이 판단. */
export function validatePolicyDays(value: string): string | null {
  return /^\d{1,4}$/.test(value.trim()) && Number(value.trim()) <= 3650 ? null : '읽기 전용 기간은 0~3650일로 입력해 주세요';
}

/** 무료체험 신청 한 줄 (#178). 파기된 신청(purged)은 담당자 개인정보가 비어 있다. */
export interface OpsTrialApplication {
  applicationId: number;
  companyName: string;
  contactName: string | null;
  email: string | null;
  phone: string | null;
  headcountBand: string;
  status: 'PENDING' | 'CREATED' | 'REJECTED';
  tenantId: string | null;
  decidedBy: string | null;
  decidedAt: string | null;
  rejectReason: string | null;
  createdAt: string;
  purged: boolean;
}

/** 운영자가 고를 수 있는 상태. 해지는 데이터 내보내기·파기 절차로만 한다. */
export type SettableTenantStatus = Exclude<TenantStatus, 'TERMINATED'>;

export interface OpsApi {
  /** 로그인한 운영자. 세션이 없으면 ApiError(401). */
  me(): Promise<{ loginId: string }>;
  login(loginId: string, password: string, totpCode: string): Promise<{ loginId: string }>;
  logout(): Promise<void>;
  tenants(): Promise<OpsTenantRow[]>;
  auditLogs(): Promise<OpsAuditEntry[]>;
  tenant(tenantId: string): Promise<OpsTenantDetail>;
  changeStatus(tenantId: string, status: SettableTenantStatus, reason: string, trialEndsAt: string | null): Promise<void>;
  setModule(tenantId: string, moduleId: string, enabled: boolean, startedAt: string | null, endsAt: string | null): Promise<OpsModuleRow>;
  setOption(tenantId: string, optionKey: string, enabled: boolean, startedAt: string | null, endsAt: string | null): Promise<OpsOptionRow>;
  /** 무료체험 신청 목록·승인(체험 고객사 생성)·거절 (#178) */
  trialApplications(): Promise<OpsTrialApplication[]>;
  approveTrial(applicationId: number): Promise<{ tenantId: string; trialEndsAt: string }>;
  rejectTrial(applicationId: number, reason: string): Promise<unknown>;
  /** 데모 데이터가 남았는지·지우기 (#178, 정식 전환 때) */
  demoData(tenantId: string): Promise<{ present: boolean }>;
  clearDemo(tenantId: string): Promise<{ removedEmployees: number }>;
  /** 데모 서버에서 사원·조직·업무 데이터를 지우고 데모 데이터를 다시 만든다(데모 계정 비밀번호가 있는 서버에서만). */
  demoRebuildStatus(): Promise<{ enabled: boolean }>;
  rebuildDemo(tenantId: string, enterCd: string, confirm: string): Promise<OpsDemoRebuildResult>;
  /** 계약 해지·데이터 내보내기·파기 확인서 (#181) */
  termination(tenantId: string): Promise<OpsTermination>;
  terminate(tenantId: string, reason: string): Promise<OpsTermination>;
  createExport(tenantId: string, includeRrn: boolean): Promise<OpsExportCreated>;
  /** 서비스 기본 로그인 배경 (#412). file 이 null 이면 초점·어둡게 하기만 바꾼다. */
  loginBackground(): Promise<OpsLoginBackground>;
  saveLoginBackground(file: Blob | null, style: PhotoStyle): Promise<OpsLoginBackground>;
  removeLoginBackground(): Promise<OpsLoginBackground>;
  /** 모듈 구독 정책 (#414). tenantId 가 null 이면 전체 기본값. 고객사 값 null 은 덮어쓰기 지우기(기본값 따름). */
  modulePolicies(tenantId: string | null): Promise<OpsModulePolicy[]>;
  setModulePolicy(tenantId: string | null, moduleId: string, policyKey: ModulePolicyKey, value: string | null): Promise<OpsModulePolicy[]>;
  /**
   * 모듈 해지 예약 (#429). 확인(진행 중 작업 건수 포함), 종료일 지정·변경, 취소. 진행 중 작업이 있는데
   * acknowledged 가 false 면 ApiError(409). 필수 모듈은 400.
   */
  moduleTermination(tenantId: string, moduleId: string): Promise<OpsModuleTermination>;
  scheduleModuleEnd(tenantId: string, moduleId: string, endsAt: string, reason: string, acknowledged: boolean): Promise<OpsModuleTermination>;
  cancelModuleEnd(tenantId: string, moduleId: string, reason: string): Promise<OpsModuleTermination>;
}

/** 모듈 진행 중 작업 한 종류의 건수 (#429). 개인정보 없이 건수만. */
export interface PendingWorkItem {
  key: string;
  label: string;
  count: number;
}

/** 모듈 해지 예약 상태 (#429). endsAt 이 null 이면 예약 없음. readOnlyUntil = 읽기 전용 마지막 날(0일 정책이면 null). */
export interface OpsModuleTermination {
  moduleId: string;
  enabled: boolean;
  startedAt: string | null;
  endsAt: string | null;
  readOnlyDays: number;
  readOnlyUntil: string | null;
  pending: PendingWorkItem[];
  pendingTotal: number;
  /** 운영자 경고(#430: 근태 읽기 전용 0일이면 종료 뒤 마지막 달 마감 불가). 옛 응답은 없을 수 있다. */
  warnings?: string[];
}

/** 내보내기 파일 기록 (#181). 파일은 내려받거나 만료되면 지운다. */
export interface OpsExportRow {
  exportId: number;
  includeRrn: boolean;
  createdBy: string;
  createdAt: string;
  expiresAt: string;
  downloadedAt: string | null;
  fileAvailable: boolean;
  tableCount: number;
  rowCount: number;
  attachCount: number;
  fileBytes: number;
}

/** 파기 확인서 (#181). tableCounts = 테이블별 삭제 행 수. */
export interface OpsDestructionCert {
  certId: number;
  tenantId: string;
  tenantName: string;
  terminatedAt: string;
  destroyedAt: string;
  retentionDays: number;
  exportId: number;
  enterCds: string[];
  totalRows: number;
  tableCounts: Record<string, number>;
  keyDestroyed: boolean;
  backupNotice: string;
  destroyedBy: string;
}

/** 데모 데이터 다시 만들기 결과: 지운 행 수(테이블별)와 단계별 성공·실패. */
export interface OpsDemoRebuildResult {
  tenantId: string;
  enterCd: string;
  deleted: Record<string, number>;
  steps: { step: string; ok: boolean; message: string | null }[];
}

export interface OpsTermination {
  tenantId: string;
  status: TenantStatus;
  terminatedAt: string | null;
  retentionDays: number;
  /** 파기할 수 있는 가장 이른 시각(해지 전이면 null) */
  destroyAfter: string | null;
  exportDownloaded: boolean;
  destroyedAt: string | null;
  exports: OpsExportRow[];
  certificate: OpsDestructionCert | null;
}

/** 만든 내보내기. password·downloadPath 는 이 응답에서 한 번만 온다. */
export interface OpsExportCreated {
  exportId: number;
  downloadPath: string;
  password: string;
  expiresAt: string;
  tableCount: number;
  rowCount: number;
  attachCount: number;
  fileBytes: number;
}

const enc = encodeURIComponent;

export const httpOpsApi: OpsApi = {
  me: () => call('GET', '/ops/auth/me'),
  login: (loginId, password, totpCode) => call('POST', '/ops/auth/login', { loginId, password, totpCode }),
  logout: () => call('POST', '/ops/auth/logout'),
  tenants: () => call('GET', '/ops/tenants'),
  auditLogs: () => call('GET', '/ops/audit-logs'),
  tenant: (id) => call('GET', `/ops/tenants/${enc(id)}`),
  changeStatus: (id, status, reason, trialEndsAt) =>
    call('PUT', `/ops/tenants/${enc(id)}/status`, { status, reason, trialEndsAt }),
  setModule: (id, moduleId, enabled, startedAt, endsAt) =>
    call('PUT', `/ops/tenants/${enc(id)}/modules/${enc(moduleId)}`, { enabled, startedAt, endsAt }),
  setOption: (id, optionKey, enabled, startedAt, endsAt) =>
    call('PUT', `/ops/tenants/${enc(id)}/options/${enc(optionKey)}`, { enabled, startedAt, endsAt }),
  trialApplications: () => call('GET', '/ops/trial-applications'),
  approveTrial: (id) => call('POST', `/ops/trial-applications/${id}/approve`),
  rejectTrial: (id, reason) => call('POST', `/ops/trial-applications/${id}/reject`, { reason }),
  demoData: (id) => call('GET', `/ops/tenants/${enc(id)}/demo-data`),
  clearDemo: (id) => call('DELETE', `/ops/tenants/${enc(id)}/demo-data`),
  demoRebuildStatus: () => call('GET', '/ops/demo-rebuild'),
  rebuildDemo: (id, enterCd, confirm) =>
    call('POST', `/ops/tenants/${enc(id)}/demo-rebuild`, { enterCd, keepLogins: ['admin'], confirm }),
  termination: (id) => call('GET', `/ops/tenants/${enc(id)}/termination`),
  terminate: (id, reason) => call('POST', `/ops/tenants/${enc(id)}/terminate`, { reason }),
  createExport: (id, includeRrn) => call('POST', `/ops/tenants/${enc(id)}/exports`, { includeRrn }),
  loginBackground: () => call('GET', '/ops/login-background'),
  saveLoginBackground: (file, style) => upload('/ops/login-background', file, { focus: style.focus, dim: String(style.dim) }),
  removeLoginBackground: () => call('DELETE', '/ops/login-background'),
  modulePolicies: (id) => call('GET', id === null ? '/ops/module-policies' : `/ops/tenants/${enc(id)}/module-policies`),
  setModulePolicy: (id, moduleId, policyKey, value) =>
    call('PUT', `${id === null ? '/ops' : `/ops/tenants/${enc(id)}`}/module-policies/${enc(moduleId)}/${enc(policyKey)}`, { value }),
  moduleTermination: (id, moduleId) => call('GET', `/ops/tenants/${enc(id)}/modules/${enc(moduleId)}/termination`),
  scheduleModuleEnd: (id, moduleId, endsAt, reason, acknowledged) =>
    call('PUT', `/ops/tenants/${enc(id)}/modules/${enc(moduleId)}/termination`, { endsAt, reason, acknowledged }),
  cancelModuleEnd: (id, moduleId, reason) =>
    call('POST', `/ops/tenants/${enc(id)}/modules/${enc(moduleId)}/termination/cancel`, { reason }),
};

export const TRIAL_STATUS_LABEL: Record<OpsTrialApplication['status'], string> = {
  PENDING: '승인 대기', CREATED: '체험 생성', REJECTED: '거절',
};

/** 상태 변경 입력 검사. 문제가 없으면 null. */
export function validateStatusChange(
  current: TenantStatus, next: SettableTenantStatus, reason: string, trialEndsAt: string,
): string | null {
  if (current === 'TERMINATED') return '해지된 고객사는 상태를 바꿀 수 없어요';
  if (!reason.trim()) return '상태를 바꾸는 사유를 입력해 주세요';
  if (reason.trim().length > 150) return '사유는 150자 이하로 입력해 주세요';
  if (next === 'TRIAL' && !trialEndsAt) return '무료체험 종료일을 입력해 주세요';
  if (next !== 'TRIAL' && next === current) return '이미 같은 상태예요';
  return null;
}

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
  TENANT_DETAIL_VIEW: '고객사 상세 조회', TENANT_STATUS_CHANGE: '고객사 상태 변경', TENANT_MODULE_CHANGE: '모듈 변경',
  TRIAL_LIST_VIEW: '체험 신청 조회', TRIAL_APPROVE: '체험 승인', TRIAL_REJECT: '체험 거절',
  TRIAL_EXPIRE: '체험 만료 정지', TRIAL_DEMO_CLEAR: '데모 데이터 지우기',
  TENANT_TERMINATE: '계약 해지', TENANT_TERMINATION_VIEW: '해지 정보 조회', TENANT_EXPORT_CREATE: '데이터 내보내기',
  TENANT_EXPORT_DOWNLOAD: '내보내기 내려받음', TENANT_DESTROY: '데이터 파기',
  SERVICE_BACKGROUND_SAVE: '기본 로그인 배경 변경', SERVICE_BACKGROUND_DELETE: '기본 로그인 배경 지우기',
  MODULE_POLICY_CHANGE: '모듈 정책 변경',
};
