/**
 * 연차 원장·반영 결과 API(#346 서버, #347 화면). 백엔드: AnnualLeaveLedgerController `/api/attendance/annual-leave-ledger`
 * (LEAVE_GRANT_MANAGE, @Screen leaveGrants, 세션 법인만). 형식은 AnnualLeaveSyncResultService 의 레코드와 같다.
 * 연차는 근로기준법 제60조 계산값이라 화면에서 일수를 고치지 않는다. 화면은 조회와 한 사원 다시 반영만 한다.
 */
import { call } from './http';
import { ApiError } from './types';

/** 반영 상태. DONE 반영함(불일치가 있으면 conflictCount>0) · UNRESOLVED 입력 보류 · FAILED 실패 · SKIPPED 입사 전. */
export type SyncStatus = 'DONE' | 'UNRESOLVED' | 'FAILED' | 'SKIPPED';
/** 목록 필터. ISSUES = 보류·실패·불일치(서버 기본값). */
export type SyncFilter = 'ISSUES' | 'UNRESOLVED' | 'CONFLICT' | 'FAILED' | 'DONE' | 'SKIPPED' | 'ALL';

export interface SyncResult {
  empId: number; empNo: string; empName: string; runDate: string; status: SyncStatus;
  unresolved: string[]; conflictCount: number; conflicts: string[]; failureReason: string | null;
  updatedBy: string; updatedAt: string;
}
export interface SyncResultPage { rows: SyncResult[]; total: number; page: number; size: number; status: SyncFilter }

export type AnnualEntryType = 'ACCRUAL' | 'USE' | 'EXPIRE' | 'SETTLEMENT';
export type LeaveBasis = 'HIRE_DATE' | 'FISCAL_YEAR';
/** 원장 한 행. days 는 "11" 또는 "15/2" 같은 분수 문자열. */
export interface AnnualLedgerEntry {
  entryId: number; entryType: AnnualEntryType; leaveBasis: LeaveBasis; accrualKind: string | null;
  grantDate: string; entryDate: string; days: string; periodFrom: string | null; periodTo: string | null;
  lastUsableDate: string | null; legalBasis: string; inputNote: string | null; createdBy: string; createdAt: string;
}
/** 발생분별 잔여 = 발생 − 사용 − 소멸. */
export interface AnnualAccrual {
  entryId: number; accrualKind: string; grantDate: string; lastUsableDate: string | null;
  accrued: string; used: string; expired: string; remaining: string; expiredOut: boolean;
}
export interface AnnualLedgerView { empId: number; accruals: AnnualAccrual[]; entries: AnnualLedgerEntry[]; lastSync: SyncResult | null }

/**
 * 연차 자동 계산 시작일(도입일). source: SETTING 법인 설정 · MODULE 근태 모듈 사용 시작일 · NONE 없음(입사일부터 계산).
 * 시작일 전 몫은 도입 시점 잔여 연차(OPENING)로 넣고, 시작일을 걸친 출근율 판단 기간은 시작일 전 평일을 출근으로 본다.
 */
export interface AnnualCutover {
  cutoverDate: string | null; source: 'SETTING' | 'MODULE' | 'NONE'; settingDate: string | null;
  moduleStartDate: string | null; openingCount: number;
}
/** 도입 시점 잔여 연차 한 사람. deletable = 아직 사용·소멸이 붙지 않음. */
export interface AnnualOpening {
  empId: number; empNo: string; empName: string; days: string; grantDate: string; lastUsableDate: string;
  note: string | null; createdBy: string; createdAt: string | null; deletable: boolean;
}
/** 잔여 연차 넣기. 사원은 empId 또는 empNo. days 는 "15"·"7.5"·"11/6". 기한을 비우면 시작일부터 1년. */
export interface AnnualOpeningInput { empId?: number; empNo?: string; days: string; lastUsableDate?: string | null; note?: string | null }
export interface AnnualOpeningResult { empNo: string | null; empId: number | null; ok: boolean; message: string | null }

export interface AnnualLeaveLedgerApi {
  syncResults(q: { status: SyncFilter; page: number; size: number }): Promise<SyncResultPage>;
  ledger(empId: number): Promise<AnnualLedgerView>;
  sync(empId: number): Promise<SyncResult>;
  cutover(): Promise<AnnualCutover>;
  /** null 이면 법인 설정을 지워 근태 모듈 사용 시작일을 쓴다. */
  saveCutover(cutoverDate: string | null): Promise<AnnualCutover>;
  openings(): Promise<AnnualOpening[]>;
  addOpening(input: AnnualOpeningInput): Promise<AnnualOpening>;
  addOpenings(rows: AnnualOpeningInput[]): Promise<AnnualOpeningResult[]>;
  deleteOpening(empId: number): Promise<void>;
}

const BASE = '/attendance/annual-leave-ledger';
export const httpAnnualLeaveLedgerApi: AnnualLeaveLedgerApi = {
  syncResults: (q) => call('GET', `${BASE}/sync-results?status=${q.status}&page=${q.page}&size=${q.size}`),
  ledger: (empId) => call('GET', `${BASE}/${empId}`),
  sync: (empId) => call('POST', `${BASE}/${empId}/sync`),
  cutover: () => call('GET', `${BASE}/cutover`),
  saveCutover: (cutoverDate) => call('PUT', `${BASE}/cutover`, { cutoverDate }),
  openings: () => call('GET', `${BASE}/openings`),
  addOpening: (input) => call('POST', `${BASE}/openings`, input),
  addOpenings: (rows) => call('POST', `${BASE}/openings/bulk`, rows),
  deleteOpening: (empId) => call('DELETE', `${BASE}/openings/${empId}`),
};

/**
 * 엑셀에서 복사해 붙여 넣은 줄 → 잔여 연차 행. 한 줄 = "사번 [탭·쉼표] 잔여일수 [사용 기한 YYYY-MM-DD] [메모]".
 * 첫 줄이 머리글(사번)이면 건너뛴다. 형식이 틀린 줄은 errors 에 줄 번호와 함께 남긴다.
 */
export function parseOpeningPaste(text: string): { rows: AnnualOpeningInput[]; errors: string[] } {
  const rows: AnnualOpeningInput[] = [];
  const errors: string[] = [];
  text.split(/\r?\n/).forEach((line, i) => {
    if (!line.trim()) return;
    const cells = line.split(line.includes('\t') ? '\t' : ',').map((c) => c.trim());
    if (i === 0 && /사번|emp/i.test(cells[0] ?? '')) return;
    const [empNo, days, last, ...rest] = cells;
    if (!empNo || !days) { errors.push(`${i + 1}번째 줄: 사번과 잔여 일수를 넣어 주세요`); return; }
    if (last && !/^\d{4}-\d{2}-\d{2}$/.test(last)) { errors.push(`${i + 1}번째 줄: 사용 기한은 YYYY-MM-DD 로 넣어 주세요`); return; }
    rows.push({ empNo, days, lastUsableDate: last || null, note: rest.join(' ').trim() || null });
  });
  return { rows, errors };
}

export const SYNC_FILTERS: { value: SyncFilter; label: string }[] = [
  { value: 'ISSUES', label: '확인 필요(보류·불일치·실패)' },
  { value: 'UNRESOLVED', label: '보류' },
  { value: 'CONFLICT', label: '불일치' },
  { value: 'FAILED', label: '실패' },
  { value: 'DONE', label: '반영함' },
  { value: 'SKIPPED', label: '입사 전' },
  { value: 'ALL', label: '전체' },
];

/** 처리가 필요한 결과인지(서버 ISSUES 필터와 같은 기준). */
export const isIssue = (r: Pick<SyncResult, 'status' | 'conflictCount'>) =>
  r.status === 'UNRESOLVED' || r.status === 'FAILED' || r.conflictCount > 0;

/** 상태 배지 문구·색. 반영했어도 불일치가 있으면 불일치로 보여 준다. */
export function syncStatusBadge(r: Pick<SyncResult, 'status' | 'conflictCount'>): { text: string; tone: 'green' | 'red' | 'amber' | 'neutral' } {
  if (r.status === 'FAILED') return { text: '실패', tone: 'red' };
  if (r.status === 'UNRESOLVED') return { text: '보류', tone: 'amber' };
  if (r.conflictCount > 0) return { text: `불일치 ${r.conflictCount}건`, tone: 'amber' };
  if (r.status === 'SKIPPED') return { text: '입사 전', tone: 'neutral' };
  return { text: '반영함', tone: 'green' };
}

/** 사유 문구 목록: 보류 사유·불일치 내용·실패 사유. */
export function syncReasons(r: SyncResult): string[] {
  if (r.status === 'FAILED') return [r.failureReason ?? '실패 사유가 기록되지 않았어요'];
  if (r.status === 'SKIPPED') return ['입사 전이라 반영하지 않았어요'];
  return [...r.unresolved, ...r.conflicts];
}

export const LEAVE_BASIS_LABEL: Record<LeaveBasis, string> = { HIRE_DATE: '입사일 기준', FISCAL_YEAR: '회계연도 기준' };
export const ACCRUAL_KIND_LABEL: Record<string, string> = {
  MONTHLY_FIRST_YEAR: '1년 미만 월 단위', ANNUAL: '연 단위', MONTHLY_LOW_ATTENDANCE: '출근율 80% 미만 월 단위', PRORATED: '비례 발생',
  OPENING: '도입 시점 잔여',
};
export const ANNUAL_ENTRY_LABEL: Record<AnnualEntryType, string> = { ACCRUAL: '발생', USE: '사용', EXPIRE: '소멸', SETTLEMENT: '퇴직 정산' };
export const accrualKindText = (k: string | null) => (k ? ACCRUAL_KIND_LABEL[k] ?? k : '');

/** 화면 테스트·VITE_API=mock 용 가짜 백엔드. syncOutcome 이 있으면 다시 반영 결과를 그것으로 바꾼다. */
export function createMockAnnualLeaveLedgerApi(opts: {
  results?: SyncResult[]; ledgers?: Record<number, AnnualLedgerView>; syncOutcome?: Record<number, Partial<SyncResult>>;
  cutover?: Partial<AnnualCutover>; openings?: AnnualOpening[];
  /** 잔여 연차를 넣을 수 있는 사원(사번 → 사번·이름·입사일). 없으면 결과 목록의 사원, 입사일 2020-01-01. */
  employees?: { empId: number; empNo: string; empName: string; hireDate: string }[];
} = {}): AnnualLeaveLedgerApi {
  let results = structuredClone(opts.results ?? DEMO_RESULTS);
  const ledgers = structuredClone(opts.ledgers ?? DEMO_LEDGERS);
  const moduleStart = opts.cutover?.moduleStartDate === undefined ? '2026-01-01' : opts.cutover.moduleStartDate;
  let setting: string | null = opts.cutover?.settingDate ?? null;
  let openings: AnnualOpening[] = structuredClone(opts.openings ?? []);
  const emps = opts.employees ?? results.map((r) => ({ empId: r.empId, empNo: r.empNo, empName: r.empName, hireDate: '2020-01-01' }));
  const cutView = (): AnnualCutover => {
    const eff = setting ?? moduleStart;
    return { cutoverDate: eff, source: setting ? 'SETTING' : moduleStart ? 'MODULE' : 'NONE', settingDate: setting,
      moduleStartDate: moduleStart, openingCount: openings.length };
  };
  const shift = (d: string, days: number) => {
    const t = new Date(`${d}T00:00:00Z`);
    t.setUTCDate(t.getUTCDate() + days);
    return t.toISOString().slice(0, 10);
  };
  const add = (input: AnnualOpeningInput): AnnualOpening => {
    const cut = cutView().cutoverDate;
    if (!cut) throw new ApiError(400, '연차 자동 계산 시작일을 먼저 정해 주세요');
    const e = emps.find((x) => (input.empId != null ? x.empId === input.empId : x.empNo === input.empNo));
    if (!e) throw new ApiError(404, `사번이 없어요: ${input.empNo ?? input.empId}`);
    if (e.hireDate >= cut) throw new ApiError(400, '시작일 뒤에 입사한 사원이라 연차가 자동으로 계산돼요');
    if (!/^(\d{1,3}(\.\d{1,2})?|\d{1,4}\s*\/\s*\d{1,4})$/.test(input.days.trim())) throw new ApiError(400, '잔여 일수는 15, 7.5, 11/6 처럼 넣어 주세요');
    if (openings.some((o) => o.empId === e.empId)) throw new ApiError(409, `이미 잔여 연차를 넣은 사원이에요(${e.empNo}). 지우고 다시 넣어 주세요`);
    const last = input.lastUsableDate || shift(`${Number(cut.slice(0, 4)) + 1}${cut.slice(4)}`, -1);
    if (last < cut) throw new ApiError(400, `사용 기한은 시작일(${cut}) 이후여야 해요`);
    const o: AnnualOpening = { empId: e.empId, empNo: e.empNo, empName: e.empName, days: input.days.trim(), grantDate: shift(cut, -1),
      lastUsableDate: last, note: input.note?.trim() || null, createdBy: 'admin', createdAt: '2026-12-26T10:00:00', deletable: true };
    openings = [...openings, o].sort((a, b) => a.empNo.localeCompare(b.empNo));
    return o;
  };
  const find = (empId: number) => {
    const r = results.find((x) => x.empId === empId);
    if (!r) throw new ApiError(404, '사원이 없어요');
    return r;
  };
  const match = (f: SyncFilter, r: SyncResult) => (f === 'ALL' ? true : f === 'ISSUES' ? isIssue(r)
    : f === 'CONFLICT' ? r.conflictCount > 0 : r.status === f);
  return {
    async syncResults({ status, page, size }) {
      const hit = results.filter((r) => match(status, r))
        .sort((a, b) => Number(!isIssue(a)) - Number(!isIssue(b)) || a.empNo.localeCompare(b.empNo));
      return structuredClone({ rows: hit.slice(page * size, page * size + size), total: hit.length, page, size, status });
    },
    async ledger(empId) {
      const r = find(empId);
      return structuredClone({ ...(ledgers[empId] ?? { empId, accruals: [], entries: [] }), empId, lastSync: r });
    },
    async sync(empId) {
      const cur = find(empId);
      const next: SyncResult = { ...cur, runDate: '2026-12-24', updatedBy: 'admin', updatedAt: '2026-12-24T09:00:00',
        ...(opts.syncOutcome?.[empId] ?? {}) };
      results = results.map((x) => (x.empId === empId ? next : x));
      return structuredClone(next);
    },
    async cutover() { return cutView(); },
    async saveCutover(date) {
      const nextEff = date ?? moduleStart;
      if (openings.length > 0 && nextEff !== cutView().cutoverDate) {
        throw new ApiError(409, '도입 시점 잔여 연차가 있어서 시작일을 바꿀 수 없어요. 잔여 연차를 먼저 지워 주세요');
      }
      setting = date;
      return cutView();
    },
    async openings() { return structuredClone(openings); },
    async addOpening(input) { return structuredClone(add(input)); },
    async addOpenings(rows) {
      if (rows.length === 0) throw new ApiError(400, '넣을 행이 없어요');
      return rows.map((r) => {
        try {
          const o = add(r);
          return { empNo: o.empNo, empId: o.empId, ok: true, message: null };
        } catch (e) {
          return { empNo: r.empNo ?? null, empId: r.empId ?? null, ok: false, message: e instanceof Error ? e.message : '실패' };
        }
      });
    },
    async deleteOpening(empId) {
      const o = openings.find((x) => x.empId === empId);
      if (!o) throw new ApiError(404, '도입 시점 잔여 연차가 없어요');
      if (!o.deletable) throw new ApiError(409, '이미 사용·소멸이 기록된 잔여 연차라 지울 수 없어요');
      openings = openings.filter((x) => x.empId !== empId);
    },
  };
}

const syncRow = (empId: number, empNo: string, empName: string, more: Partial<SyncResult> = {}): SyncResult => ({
  empId, empNo, empName, runDate: '2026-12-23', status: 'DONE', unresolved: [], conflictCount: 0, conflicts: [],
  failureReason: null, updatedBy: 'BATCH', updatedAt: '2026-12-23T02:00:00', ...more,
});
const DEMO_RESULTS: SyncResult[] = [
  syncRow(1, 'E0001', '김예시'),
  syncRow(2, 'E0002', '이샘플', { status: 'UNRESOLVED', unresolved: ['2026-03-02 ~ 2026-03-31 출근율 계산에 필요한 근태 마감이 없어요'] }),
  syncRow(3, 'E0003', '박가짜', { conflictCount: 1, conflicts: ['ANNUAL 2026-01-01: 원장 15일, 재계산 16일'] }),
  syncRow(4, 'E0004', '최데모', { status: 'FAILED', failureReason: '입사일이 없어요' }),
];
const DEMO_LEDGERS: Record<number, AnnualLedgerView> = {
  1: {
    empId: 1, lastSync: null,
    accruals: [{ entryId: 11, accrualKind: 'ANNUAL', grantDate: '2026-01-01', lastUsableDate: '2026-12-31',
      accrued: '15', used: '3/2', expired: '0', remaining: '27/2', expiredOut: false }],
    entries: [
      { entryId: 11, entryType: 'ACCRUAL', leaveBasis: 'FISCAL_YEAR', accrualKind: 'ANNUAL', grantDate: '2026-01-01', entryDate: '2026-01-01',
        days: '15', periodFrom: '2025-01-01', periodTo: '2025-12-31', lastUsableDate: '2026-12-31', legalBasis: '근로기준법 제60조 제1항',
        inputNote: null, createdBy: 'BATCH', createdAt: '2026-01-01T02:00:00' },
      { entryId: 12, entryType: 'USE', leaveBasis: 'FISCAL_YEAR', accrualKind: 'ANNUAL', grantDate: '2026-01-01', entryDate: '2026-03-05',
        days: '3/2', periodFrom: null, periodTo: null, lastUsableDate: null, legalBasis: '근로기준법 제60조 제5항',
        inputNote: null, createdBy: 'BATCH', createdAt: '2026-03-06T02:00:00' },
    ],
  },
};

export const annualLeaveLedgerApi: AnnualLeaveLedgerApi = import.meta.env.VITE_API === 'mock'
  ? createMockAnnualLeaveLedgerApi() : httpAnnualLeaveLedgerApi;
