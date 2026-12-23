/**
 * 휴가 발생 규칙 API(#160 서버, #343 화면). 백엔드: LeaveGrantController `/api/attendance/leave-grant-rules`.
 * 형식은 LeaveGrantService.RuleRequest·RuleView 와 같다. 법정 연차는 이 규칙으로 만들지 않는다
 * (근로기준법 제60조 계산으로 연차 원장이 자동 발생).
 */
import { IN_USE_MESSAGE, type UsagePage, type UsageSummary } from './codes';
import { call } from './http';
import { EMPTY_TARGET_RULE, type TargetRule } from './targetRules';
import { ApiError } from './types';

/** 발생 주기. 백엔드 LeaveGrantRules.Cycle */
export type GrantCycle = 'HIRE_ANNIVERSARY' | 'FISCAL_YEAR' | 'MONTHLY' | 'PERIOD';
/** 유효기간. 백엔드 LeaveGrantRules.Validity */
export type ValidityType = 'MONTHS' | 'YEAR_END' | 'PERIOD_END';

export const GRANT_CYCLES: { value: GrantCycle; label: string; hint: string }[] = [
  { value: 'HIRE_ANNIVERSARY', label: '매년 입사일', hint: '입사 n주년마다(2월 29일 입사자는 평년 2월 28일)' },
  { value: 'FISCAL_YEAR', label: '매년 회계연도 시작일', hint: '연차 산정 설정의 시작 월일(없으면 1월 1일)' },
  { value: 'MONTHLY', label: '매월 입사 해당일', hint: '입사 n개월마다(해당일이 없는 달은 말일)' },
  { value: 'PERIOD', label: '기간 한정', hint: '매년 기간 시작일에 발생(예: 여름휴가 7월 1일 ~ 8월 31일)' },
];
export const VALIDITY_TYPES: { value: ValidityType; label: string }[] = [
  { value: 'MONTHS', label: '발생일부터 N개월' },
  { value: 'YEAR_END', label: '발생한 해 12월 31일까지' },
  { value: 'PERIOD_END', label: '기간 끝까지' },
];

export interface GrantStep { minServiceMonths: number; days: number }
export interface LeaveGrantRuleInput {
  leaveTypeCode: string; ruleName: string; grantCycle: GrantCycle; periodStart: string | null; periodEnd: string | null;
  validityType: ValidityType; validityMonths: number | null; target: TargetRule | null; carryOver: boolean;
  carryOverLimitDays: number | null; validFrom: string | null; validTo: string | null; active: boolean; steps: GrantStep[];
}
export interface LeaveGrantRule extends LeaveGrantRuleInput { ruleId: number; validFrom: string }

/** 직원별 부여·잔여 조회 조건(#344). status: EMPLOYED(재직·휴직, 기본)·ACTIVE·ON_LEAVE·RETIRED·ALL. deptId 는 하위 부서 포함. */
export type EmpStatusFilter = 'EMPLOYED' | 'ACTIVE' | 'ON_LEAVE' | 'RETIRED' | 'ALL';
export interface LedgerSummaryQuery { leaveTypeCode?: string; deptId?: number | null; status?: EmpStatusFilter; q?: string; page?: number; size?: number }
/** 일수는 원장과 같은 분수 문자열("11/2"). remaining 은 소멸분 제외, pending(결재 중)은 빼지 않고 따로. */
export interface LedgerTypeSummary { leaveTypeCode: string; granted: string; used: string; remaining: string; pending: string }
export interface LedgerSummaryRow {
  empId: number; empNo: string; empName: string; deptId: number | null; deptName: string | null; empStatus: string; leaves: LedgerTypeSummary[];
}
export interface LedgerSummaryPage { rows: LedgerSummaryRow[]; total: number; page: number; size: number }
/** 백엔드 LeaveGrantService.GrantBalance·EntryView·LedgerView */
export interface GrantBalance {
  grantId: number; leaveTypeCode: string; validFrom: string | null; validTo: string | null; granted: string; used: string; remaining: string; expired: boolean;
}
export interface LedgerEntry {
  entryId: number; leaveTypeCode: string; entryType: 'GRANT' | 'USE' | 'EXPIRE' | 'ADJUST'; source: string; grantId: number | null;
  ruleId: number | null; requestId: number | null; entryDate: string; days: string; validFrom: string | null; validTo: string | null;
  memo: string | null; createdBy: string | null;
}
export interface LedgerView { empId: number; grants: GrantBalance[]; entries: LedgerEntry[] }

export interface LeaveGrantApi {
  rules(): Promise<LeaveGrantRule[]>;
  create(input: LeaveGrantRuleInput): Promise<LeaveGrantRule>;
  update(ruleId: number, input: LeaveGrantRuleInput): Promise<LeaveGrantRule>;
  remove(ruleId: number): Promise<void>;
  usages(ruleId: number): Promise<UsageSummary>;
  usageRows(ruleId: number, table: string, page: number): Promise<UsagePage>;
  ledgerSummary(query: LedgerSummaryQuery): Promise<LedgerSummaryPage>;
  ledger(empId: number): Promise<LedgerView>;
}

const BASE = '/attendance/leave-grant-rules';
const LEDGER_BASE = '/attendance/leave-ledger';
const summaryParams = (q: LedgerSummaryQuery) => {
  const p = new URLSearchParams();
  if (q.leaveTypeCode) p.set('leaveTypeCode', q.leaveTypeCode);
  if (q.deptId != null) p.set('deptId', String(q.deptId));
  if (q.status) p.set('status', q.status);
  if (q.q && q.q.trim()) p.set('q', q.q.trim());
  p.set('page', String(q.page ?? 0));
  if (q.size) p.set('size', String(q.size));
  return p.toString();
};
export const httpLeaveGrantApi: LeaveGrantApi = {
  rules: () => call('GET', BASE),
  create: (input) => call('POST', BASE, input),
  update: (ruleId, input) => call('PUT', `${BASE}/${ruleId}`, input),
  remove: (ruleId) => call('DELETE', `${BASE}/${ruleId}`),
  usages: (ruleId) => call('GET', `${BASE}/${ruleId}/usages`),
  usageRows: (ruleId, table, page) => call('GET', `${BASE}/${ruleId}/usages?table=${encodeURIComponent(table)}&page=${page}`),
  ledgerSummary: (q) => call('GET', `${LEDGER_BASE}/summary?${summaryParams(q)}`),
  ledger: (empId) => call('GET', `${LEDGER_BASE}?empId=${empId}`),
};

/** 원장 일수 문자열("11/2", "-1") → 화면 표시("5.5", "-1"). 휴가 일수라 금액 계산이 아니다. */
export function daysText(s: string): string {
  const [n, d] = s.split('/');
  if (d === undefined) return n;
  const v = Number(n) / Number(d);
  return Number.isFinite(v) ? String(Math.round(v * 100) / 100) : s;
}

/** 원장 행 출처(백엔드 V084 entry_type·source). */
export function entrySourceLabel(e: Pick<LedgerEntry, 'entryType' | 'source'>): string {
  switch (e.entryType) {
    case 'USE': return '사용';
    case 'EXPIRE': return '소멸';
    case 'ADJUST': return e.source === 'BATCH' ? '조정(소멸 정리)' : '조정';
    default:
      return ({ RULE: '규칙 배치', MANUAL: '수동 부여', IMPORT: 'CSV 일괄', CARRY: '이월' } as Record<string, string>)[e.source] ?? e.source;
  }
}

export const EMP_STATUS_FILTERS: { value: EmpStatusFilter; label: string }[] = [
  { value: 'EMPLOYED', label: '재직(휴직 포함)' }, { value: 'ACTIVE', label: '재직' }, { value: 'ON_LEAVE', label: '휴직' },
  { value: 'RETIRED', label: '퇴직' }, { value: 'ALL', label: '전체' },
];

export const cycleLabel = (c: string) => GRANT_CYCLES.find((x) => x.value === c)?.label ?? c;
export const mmddText = (s: string | null) => (s && s.length === 4 ? `${Number(s.slice(0, 2))}월 ${Number(s.slice(2))}일` : '');
export const validityText = (r: Pick<LeaveGrantRuleInput, 'validityType' | 'validityMonths' | 'periodEnd'>) => {
  if (r.validityType === 'MONTHS') return `발생일부터 ${r.validityMonths ?? '?'}개월`;
  if (r.validityType === 'YEAR_END') return '발생한 해 12월 31일까지';
  return r.periodEnd ? `기간 끝(${mmddText(r.periodEnd)})까지` : '기간 끝까지';
};
/** 대상 요약. target null = 모든 재직 사원(서버 규칙). */
export const targetText = (t: TargetRule | null) => {
  if (!t || (t.groups.length === 0 && t.include.length === 0 && t.exclude.length === 0)) return '모든 재직 사원';
  const parts = [t.groups.length > 0 ? `조건 묶음 ${t.groups.length}개` : null,
    t.include.length > 0 ? `개별 포함 ${t.include.length}명` : null, t.exclude.length > 0 ? `제외 ${t.exclude.length}명` : null];
  return parts.filter(Boolean).join(' · ');
};

const MMDD = /^(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])$/;
const DAYS_IN_MONTH = [31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
const isMmdd = (s: string | null) => !!s && MMDD.test(s) && Number(s.slice(2)) <= DAYS_IN_MONTH[Number(s.slice(0, 2)) - 1];
/** 0.5일 단위(서버 LeaveGrantRules.halfDays). 휴가 일수라 금액이 아니고, 2배 해서 정수인지만 본다. */
const isHalfDays = (d: number) => Number.isFinite(d) && Number.isInteger(d * 2);
const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** 저장 전 입력 검사. 백엔드 LeaveGrantService.toRow·checkSteps 와 같은 규칙(서버도 다시 검사한다). */
export function validateRule(r: LeaveGrantRuleInput): string | null {
  if (!r.leaveTypeCode) return '휴가 종류를 골라 주세요';
  const name = r.ruleName.trim();
  if (!name || name.length > 100) return '규칙 이름을 100자 이내로 넣어 주세요';
  if (r.grantCycle === 'PERIOD') {
    if (!isMmdd(r.periodStart) || !isMmdd(r.periodEnd)) return '기간 시작·끝 월일을 MMDD 로 넣어 주세요(2월 29일 제외)';
  } else if (r.periodStart !== null || r.periodEnd !== null) return '기간은 기간 한정 주기에만 넣어요';
  if (r.validityType === 'MONTHS') {
    if (r.validityMonths === null || !Number.isInteger(r.validityMonths) || r.validityMonths < 1 || r.validityMonths > 120) {
      return '유효 개월 수는 1~120 사이로 넣어 주세요';
    }
  } else if (r.validityMonths !== null) return "유효 개월 수는 '발생일부터 N개월'에만 넣어요";
  if (r.validityType === 'PERIOD_END' && r.grantCycle !== 'PERIOD') return "'기간 끝까지' 유효기간은 기간 한정 주기에만 쓸 수 있어요";
  if (r.carryOver) {
    if (r.carryOverLimitDays === null || !(r.carryOverLimitDays > 0)) return '이월 한도 일수를 넣어 주세요';
    if (!isHalfDays(r.carryOverLimitDays)) return '일수는 0.5일 단위로 넣어 주세요';
  } else if (r.carryOverLimitDays !== null) return '이월하지 않으면 이월 한도를 넣지 않아요';
  if ((r.validFrom && !DATE.test(r.validFrom)) || (r.validTo && !DATE.test(r.validTo))) return '날짜는 YYYY-MM-DD 로 넣어 주세요';
  if (r.validFrom && r.validTo && r.validTo < r.validFrom) return '규칙 종료일은 시작일과 같거나 뒤여야 해요';
  if (r.steps.length < 1 || r.steps.length > 50) return '근속 구간을 1~50개 넣어 주세요';
  const seen = new Set<number>();
  for (const s of r.steps) {
    if (!Number.isInteger(s.minServiceMonths) || s.minServiceMonths < 0 || s.minServiceMonths > 1200 || !Number.isFinite(s.days)) {
      return '근속월수는 0~1200, 일수는 꼭 넣어 주세요';
    }
    if (seen.has(s.minServiceMonths)) return `같은 근속월수 구간이 두 번 있어요: ${s.minServiceMonths}`;
    seen.add(s.minServiceMonths);
    if (s.days < 0) return '일수는 0 이상이어야 해요';
    if (!isHalfDays(s.days)) return '일수는 0.5일 단위로 넣어 주세요';
  }
  if (!r.steps.some((s) => s.days > 0)) return '일수가 있는 구간이 하나는 있어야 해요';
  return null;
}

/** 원장 사용처(백엔드 SettingReferences.LEAVE_GRANT_RULE = leave_ledger.rule_id). */
const LEDGER = { table: 'LEAVE_LEDGER', label: '휴가 원장', dateLabel: '발생일' };

/**
 * 브라우저 안의 가짜 백엔드(VITE_API=mock·화면 테스트). usages = 규칙 ID → 원장 행.
 * rowsVisible=false 면 EMP_READ_ALL 이 없는 계정처럼 건수만 준다.
 */
export function createMockLeaveGrantApi(opts: {
  rules?: LeaveGrantRule[]; usages?: Record<number, { empNo: string; name: string; date: string | null }[]>; rowsVisible?: boolean;
  summaryRows?: LedgerSummaryRow[]; ledgers?: Record<number, LedgerView>;
} = {}): LeaveGrantApi {
  const summaryRows = structuredClone(opts.summaryRows ?? DEMO_SUMMARY);
  const ledgers = structuredClone(opts.ledgers ?? DEMO_LEDGERS);
  let rules = structuredClone(opts.rules ?? DEMO_RULES);
  const usages = structuredClone(opts.usages ?? { 1: [{ empNo: 'E0001', name: '김예시', date: '2026-03-02' }] });
  const rowsVisible = opts.rowsVisible ?? true;
  let nextId = Math.max(0, ...rules.map((r) => r.ruleId)) + 1;
  const find = (id: number) => {
    const r = rules.find((x) => x.ruleId === id);
    if (!r) throw new ApiError(404, '휴가 발생 규칙이 없어요');
    return r;
  };
  const check = (input: LeaveGrantRuleInput) => {
    const err = validateRule(input);
    if (err) throw new ApiError(400, err);
  };
  const today = () => new Date().toISOString().slice(0, 10);
  return {
    async rules() { return structuredClone(rules); },
    async create(input) {
      check(input);
      const r: LeaveGrantRule = { ...structuredClone(input), ruleName: input.ruleName.trim(), ruleId: nextId++, validFrom: input.validFrom ?? today() };
      rules = [...rules, r];
      return structuredClone(r);
    },
    async update(ruleId, input) {
      const cur = find(ruleId);
      if (input.leaveTypeCode !== cur.leaveTypeCode) throw new ApiError(400, '규칙의 휴가 종류는 바꿀 수 없어요. 새 규칙을 만들어 주세요');
      check(input);
      const r: LeaveGrantRule = { ...structuredClone(input), ruleName: input.ruleName.trim(), ruleId, validFrom: input.validFrom ?? today() };
      rules = rules.map((x) => (x.ruleId === ruleId ? r : x));
      return structuredClone(r);
    },
    async remove(ruleId) {
      find(ruleId);
      const n = usages[ruleId]?.length ?? 0;
      if (n > 0) throw new ApiError(409, `${IN_USE_MESSAGE} (${LEDGER.label} ${n}건)`);
      rules = rules.filter((x) => x.ruleId !== ruleId);
    },
    async usages(ruleId) {
      find(ruleId);
      const n = usages[ruleId]?.length ?? 0;
      return { groupCode: 'LEAVE_GRANT_RULE', code: String(ruleId), total: n, rowsVisible,
        tables: n > 0 ? [{ table: LEDGER.table, label: LEDGER.label, count: n }] : [] };
    },
    async usageRows(ruleId, table, page) {
      find(ruleId);
      if (!rowsVisible) throw new ApiError(403, '사용처 사원 목록은 전체 사원 조회 권한이 있어야 볼 수 있어요. 건수만 볼 수 있어요');
      if (table !== LEDGER.table) throw new ApiError(400, `휴가 발생 규칙을 참조하지 않는 테이블이에요: ${table}`);
      const all = usages[ruleId] ?? [];
      const size = 20;
      return { ...LEDGER, total: all.length, page, size, rows: all.slice(page * size, page * size + size) };
    },
    async ledgerSummary(q) {
      const status = q.status ?? 'EMPLOYED';
      const needle = (q.q ?? '').trim().toLowerCase();
      const hit = summaryRows
        .filter((r) => status === 'ALL' || (status === 'EMPLOYED' ? r.empStatus !== 'RETIRED' : r.empStatus === status))
        .filter((r) => q.deptId == null || r.deptId === q.deptId)
        .filter((r) => !needle || r.empName.toLowerCase().includes(needle) || r.empNo.toLowerCase().includes(needle))
        .map((r) => ({ ...r, leaves: q.leaveTypeCode ? r.leaves.filter((l) => l.leaveTypeCode === q.leaveTypeCode) : r.leaves }));
      const size = q.size || 50;
      const page = q.page ?? 0;
      return structuredClone({ rows: hit.slice(page * size, page * size + size), total: hit.length, page, size });
    },
    async ledger(empId) {
      if (!summaryRows.some((r) => r.empId === empId)) throw new ApiError(404, '사원이 없어요');
      return structuredClone(ledgers[empId] ?? { empId, grants: [], entries: [] });
    },
  };
}

/** 데모 직원별 요약·원장(명백한 가짜 사원). */
const DEMO_SUMMARY: LedgerSummaryRow[] = [
  { empId: 1, empNo: 'E0001', empName: '김예시', deptId: null, deptName: '인사팀', empStatus: 'ACTIVE',
    leaves: [{ leaveTypeCode: 'CONDOLENCE', granted: '5', used: '1/2', remaining: '9/2', pending: '1' }] },
  { empId: 2, empNo: 'E0002', empName: '이예시', deptId: null, deptName: '개발팀', empStatus: 'ACTIVE', leaves: [] },
];
const DEMO_LEDGERS: Record<number, LedgerView> = {
  1: {
    empId: 1,
    grants: [{ grantId: 10, leaveTypeCode: 'CONDOLENCE', validFrom: '2026-03-02', validTo: '2027-03-01', granted: '5', used: '1/2', remaining: '9/2', expired: false }],
    entries: [
      { entryId: 10, leaveTypeCode: 'CONDOLENCE', entryType: 'GRANT', source: 'RULE', grantId: null, ruleId: 1, requestId: null,
        entryDate: '2026-03-02', days: '5', validFrom: '2026-03-02', validTo: '2027-03-01', memo: null, createdBy: 'BATCH' },
      { entryId: 11, leaveTypeCode: 'CONDOLENCE', entryType: 'USE', source: 'LEAVE', grantId: 10, ruleId: null, requestId: 3,
        entryDate: '2026-05-04', days: '1/2', validFrom: null, validTo: null, memo: null, createdBy: 'hr1' },
    ],
  },
};

/** 데모 규칙(회사 약정휴가 예시, 법령 수치 아님). */
const DEMO_RULES: LeaveGrantRule[] = [
  {
    ruleId: 1, leaveTypeCode: 'CONDOLENCE', ruleName: '근속 리프레시 휴가', grantCycle: 'HIRE_ANNIVERSARY', periodStart: null, periodEnd: null,
    validityType: 'MONTHS', validityMonths: 12, target: null, carryOver: false, carryOverLimitDays: null,
    validFrom: '2026-01-01', validTo: null, active: true, steps: [{ minServiceMonths: 36, days: 3 }, { minServiceMonths: 60, days: 5 }],
  },
  {
    ruleId: 2, leaveTypeCode: 'FOUNDATION_DAY', ruleName: '여름휴가', grantCycle: 'PERIOD', periodStart: '0701', periodEnd: '0831',
    validityType: 'PERIOD_END', validityMonths: null, target: { ...EMPTY_TARGET_RULE }, carryOver: false, carryOverLimitDays: null,
    validFrom: '2026-01-01', validTo: null, active: true, steps: [{ minServiceMonths: 0, days: 3 }],
  },
];

export const leaveGrantApi: LeaveGrantApi = import.meta.env.VITE_API === 'mock' ? createMockLeaveGrantApi() : httpLeaveGrantApi;
