/**
 * 급여 차수와 단계 API (#416). 백엔드: PayRunController(`/api/pay-runs`, PAYROLL_CLOSE, 되돌리기는 PAYROLL_CLOSE_REVERT).
 * 법인은 세션의 현재 법인. 정기 차수 단계는 서버가 급여 월(work_period PAYROLL_MONTH)과 함께 움직인다(설계 3.3 D4).
 * 계좌는 이 API 에 없다. 금액은 지급 항목 계산 결과(calculate·results, #417)에만 있다.
 */
import type { Progress } from '../components/ui/ProgressDialog';
import type { InstallmentDecision } from './payExtResults';
import { call } from './http';
import type { TargetRule } from './targetRules';
import { ApiError } from './types';
import { download, type DownloadedFile } from './employeeImport';

export type RunKind = 'REGULAR' | 'BONUS' | 'OTHER';
export type CalcMode = 'INTERNAL' | 'EXTERNAL';
export type RunStage = 'INPUT' | 'CALCULATED' | 'CONFIRMED' | 'PAID';

export const RUN_KIND_LABEL: Record<RunKind, string> = { REGULAR: '정기', BONUS: '상여', OTHER: '기타' };
export const CALC_MODE_LABEL: Record<CalcMode, string> = { INTERNAL: '우리 계산', EXTERNAL: '외부 결과 확정' };
export const STAGE_LABEL: Record<RunStage, string> = { INPUT: '입력', CALCULATED: '계산', CONFIRMED: '확정', PAID: '지급' };

/** 목록 한 행. payMonth 는 YYYY-MM, 날짜는 YYYY-MM-DD. targetRule 은 서버 저장 JSON 문자열(목록에서는 쓰지 않는다). */
export interface PayRun {
  runId: number; payMonth: string; runSeq: number; runKind: RunKind; runName: string; payDate: string;
  calcMode: CalcMode; stage: RunStage; targetRule: string | null; targetsLoadedAt: string | null;
}

export interface RunCheck { code: string; level: 'WARN' | 'BLOCK'; message: string }
export interface RunTarget {
  empId: number; empNo: string | null; name: string | null; hireDate: string; retireDate: string | null;
  joined: boolean; retired: boolean; onLeave: boolean;
}
export interface RunHist { action: 'ADVANCE' | 'REVERT'; fromStage: RunStage; toStage: RunStage; reason: string | null; actorLoginId: string; actedAt: string }

export interface PayRunDetail {
  externalBatchId?: number | null;
  runId: number; payMonth: string; runSeq: number; runKind: RunKind; runName: string; payDate: string; calcMode: CalcMode;
  stage: RunStage; stages: RunStage[]; editable: boolean; targetRule: TargetRule | null; targetsLoadedAt: string | null;
  targetCount: number; targets: RunTarget[]; checks: RunCheck[]; history: RunHist[];
}

/** 만들기·수정. 수정에서 payMonth·runKind·calcMode 는 서버가 보지 않는다. targetRule null = 귀속월 재직자 전체. */
export interface PayRunSave {
  payMonth: string; runKind: RunKind; runName: string; payDate: string; calcMode: CalcMode; targetRule: TargetRule | null;
}

export interface PaySetting { startMonth: string | null }

/**
 * 지급 항목 계산 결과(#417, PayCalcService.ResultView). 금액은 원 단위 정수. basis 는 식과 쓴 값(계산 근거).
 * 다른 사람 급여라 서버가 조회할 때마다 대상자별 조회 로그를 남긴다.
 */
export interface CalcLine { itemCode: string; itemName: string; amount: number; quantity: number | null; taxable: number; nontax: number; nontaxKind: string | null; basis: string | null }
/** note = 경고가 아닌 확인 사항(그 달 입력이 없어 0으로 본 항목 등, 2026-12-27). 옛 응답은 없음(= 경고). */
export interface CalcWarning { itemCode: string | null; code: string; message: string; note?: boolean; itemName?: string | null }
/** 4대보험 결과(#418). employeeAmount = premium + settleAmount(원장 정산 금액). */
export interface CalcInsurance {
  insurance: 'NATIONAL_PENSION' | 'HEALTH' | 'LONG_TERM_CARE' | 'EMPLOYMENT' | 'INDUSTRIAL_ACCIDENT'; baseApplied: number; premium: number;
  settleAmount: number; employeeAmount: number; employerAmount: number; exempt: boolean; basis: string;
}
export const INSURANCE_LABEL: Record<CalcInsurance['insurance'], string> = {
  NATIONAL_PENSION: '국민연금', HEALTH: '건강보험', LONG_TERM_CARE: '장기요양보험', EMPLOYMENT: '고용보험', INDUSTRIAL_ACCIDENT: '산재보험',
};
/** incomeTax·localTax 가 null 이면 세액을 계산하지 못함(경고에 사유). 옛 응답·데모는 없을 수 있다. */
export interface CalcEmpResult {
  empId: number; gross: number; taxable: number; nontax: number; lines: CalcLine[]; warnings: CalcWarning[]; insurances: CalcInsurance[];
  incomeTax?: number | null; localTax?: number | null; taxBasis?: string | null;
  /** 공제 항목(급여항목 관리의 공제: 원장 금액 + 사원 고정 공제, 2026-12-28). 옛 응답은 없음. */
  deductions?: CalcDeduction[];
  carryBalance?: number;
}
export interface CalcDeduction { itemCode: string; itemName: string; amount: number; basis: string }
/** 차수 금액 조정(2026-12-30): 담당자가 정한 금액으로 고정. 다시 계산해도 유지된다. 소득세·지방소득세는 INCOME_TAX·LOCAL_TAX. */
export interface CalcAdjustment { empId: number; itemCode: string; itemName: string; amount: number; reason: string; createdBy: string; createdAt: string | null }
export interface AdjustSave { empId: number; itemCode: string; amount: number; reason: string }
export const TAX_ADJUST_CODES = { income: 'INCOME_TAX', local: 'LOCAL_TAX' } as const;
export const ADJUST_REASON_MAX = 200;
/** 보험 줄 조정은 차액만큼 그 보험 정산 금액(급여 입력 원장)을 넣는다(서버 PayCalcService.adjustInsurance). */
export const isInsuranceAdjust = (code: string) => ['NATIONAL_PENSION', 'HEALTH', 'LONG_TERM_CARE', 'EMPLOYMENT'].includes(code);

/** 조정 입력 검사(서버와 같은 규칙). 통과하면 null. */
export function validateAdjust(a: { amount: string; reason: string }): string | null {
  if (!/^\d+$/.test(a.amount)) return '금액은 0 이상 원 단위 정수로 넣어 주세요';
  const r = a.reason.trim();
  if (!r || r.length > ADJUST_REASON_MAX) return `조정 사유를 ${ADJUST_REASON_MAX}자 이내로 넣어 주세요`;
  return null;
}

/**
 * 공제 합계 = 소득세 + 지방소득세 + 4대보험 근로자 공제(정산 포함) + 공제 항목. 실지급액 = 지급 합계 − 공제 합계.
 * taxMissing = 세액 미계산(0으로 셈).
 */
export function netPay(r: CalcEmpResult): { deduction: number; net: number; taxMissing: boolean } {
  const insurance = r.insurances.reduce((n, i) => n + i.employeeAmount, 0);
  const items = (r.deductions ?? []).reduce((n, d) => n + d.amount, 0);
  const taxMissing = r.incomeTax == null || r.localTax == null;
  const deduction = insurance + items + (r.incomeTax ?? 0) + (r.localTax ?? 0);
  return { deduction, net: r.gross - deduction, taxMissing };
}
export interface CalcResult {
  runId: number; stage: RunStage; calcVersion: number | null; calculatedAt: string | null; calculatedBy: string | null;
  empCount: number; warningCount: number; results: CalcEmpResult[];
  /** 확인 사항 수(경고 수에 넣지 않음). 옛 응답은 없음. */
  noteCount?: number;
}
/** 지급 항목을 계산할 수 있는 단계(서버 PayCalcService.CALCULABLE). 확정 뒤에는 서버가 409 로 거부한다. */
/** 급여대장(#420). 확정·지급 차수는 확정본(그때 이름·부서·항목 이름), 그 전은 계산 결과로 만든다. */
export type LedgerKind = 'PAY' | 'DEDUCT' | 'EMPLOYER';
export interface LedgerColumn { kind: LedgerKind; itemCode: string; itemName: string }
export interface LedgerLine { kind: LedgerKind; itemCode: string; itemName: string; amount: number; quantity: number | null; basis: string | null }
export interface LedgerRow {
  empId: number; empNo: string; empName: string; siteName: string | null; deptId: number | null; deptName: string | null;
  workDays: number | null; workMinutes: number | null; overtimeMin: number | null; nightMin: number | null; holidayMin: number | null;
  gross: number; deductionTotal: number; net: number; employerAmount: number; prevGross: number | null; prevNet: number | null;
  lines: LedgerLine[];
}
export interface LedgerTotals {
  empCount: number; gross: number; deduction: number; net: number; employer: number; laborCost: number;
  prevGross: number | null; prevNet: number | null; columns: (LedgerColumn & { amount: number })[];
}
export interface PayLedger {
  runId: number; payMonth: string; runName: string; stage: RunStage; confirmed: boolean; confirmNo: number | null;
  confirmedAt: string | null; confirmedBy: string | null; prevRunId: number | null; prevPayMonth: string | null;
  columns: LedgerColumn[]; rows: LedgerRow[]; totals: LedgerTotals; checks: RunCheck[];
}
export type LedgerChoice = Pick<PayRun, 'runId' | 'payMonth' | 'runSeq' | 'runName'>;
export type LedgerAmounts = Pick<LedgerTotals, 'gross' | 'deduction' | 'net'>;
export type LedgerPerson = Pick<LedgerRow, 'empNo' | 'empName' | 'deptName'> & { amounts: LedgerAmounts };
export interface LedgerComparison {
  current: LedgerAmounts; base: LedgerAmounts; delta: LedgerAmounts; reconciled: boolean;
  rows: {
    empId: number; current: LedgerPerson | null; base: LedgerPerson | null; delta: LedgerAmounts;
    items: {
      kind: 'PAY' | 'DEDUCT'; itemCode: string; currentName: string | null; baseName: string | null;
      current: number | null; base: number | null; delta: number;
    }[];
  }[];
}
export interface LedgerFilter { deptId?: number; empId?: number }

function ledgerQuery(f: LedgerFilter = {}) {
  const q = new URLSearchParams();
  if (f.deptId != null) q.set('deptId', String(f.deptId));
  if (f.empId != null) q.set('empId', String(f.empId));
  const s = q.toString();
  return s ? `?${s}` : '';
}

export const CALCULABLE: RunStage[] = ['INPUT', 'CALCULATED'];

/** 저장 전 검사(서버 PayRunService 와 같은 기준). 통과하면 null, 아니면 문구. */
/** 'YYYY-MM' 에 n 달을 더한다(차수 조회 기간). */
export function addMonths(ym: string, n: number): string {
  const [y, m] = ym.split('-').map(Number);
  const t = y * 12 + (m - 1) + n;
  return `${String(Math.floor(t / 12)).padStart(4, '0')}-${String((t % 12) + 1).padStart(2, '0')}`;
}

/** 귀속월 말일(YYYY-MM-DD). 서버 PayRunService.loadTargets 가 대상자 조건을 이 날짜로 본다. */
export function monthEnd(ym: string): string {
  const [y, m] = ym.split('-').map(Number);
  return `${ym}-${String(new Date(Date.UTC(y, m, 0)).getUTCDate()).padStart(2, '0')}`;
}

/** 이름을 비운 새 차수의 이름(서버 PayRunService.autoName 과 같은 규칙): 귀속월의 월 + 종류 + 순번. */
export function autoRunName(payMonth: string, kind: RunKind, seq = 1): string {
  const m = Number(payMonth.slice(5, 7));
  const label = kind === 'REGULAR' ? '정기 급여' : kind === 'BONUS' ? '상여' : '기타 급여';
  return `${Number.isFinite(m) && m > 0 ? m : ''}월 ${label} ${seq}차`;
}

/** isNew = 새 차수(이름을 비우면 서버가 만든다). */
export function validatePayRun(f: PayRunSave, startMonth: string | null, isNew = false, currentMode: CalcMode = 'INTERNAL'): string | null {
  if (!/^\d{4}-\d{2}$/.test(f.payMonth)) return '귀속월을 골라 주세요';
  if (startMonth && f.payMonth < startMonth) return `급여 시작 귀속월(${startMonth}) 전 달은 차수를 만들 수 없어요`;
  const name = f.runName.trim();
  if ((!name && !isNew) || name.length > 100) return '차수 이름은 1~100자로 적어 주세요';
  if (!f.payDate) return '지급일을 넣어 주세요';
  if (f.calcMode !== currentMode) return '외부 결과 확정은 차수의 외부 대조 탭에서 묶음과 함께 골라 주세요';
  return null;
}

export type PayOperation = 'CALCULATE' | 'RECALCULATE' | 'CONFIRM';
export interface PayJob extends Progress { jobId: string; runId: number; operation: PayOperation }

export interface PayRunApi {
  startJob(id: number, operation: PayOperation): Promise<PayJob>;
  runningJobs(): Promise<PayJob[]>;
  job(jobId: string): Promise<PayJob>;
  list(from?: string, to?: string): Promise<PayRun[]>;
  detail(id: number): Promise<PayRunDetail>;
  create(req: PayRunSave): Promise<PayRunDetail>;
  update(id: number, req: PayRunSave): Promise<PayRunDetail>;
  remove(id: number): Promise<void>;
  reloadTargets(id: number): Promise<PayRunDetail>;
  changeMode(id: number, calcMode: CalcMode, batchId: number | null, decisions?: InstallmentDecision[]): Promise<PayRunDetail>;
  advance(id: number, from: RunStage): Promise<PayRunDetail>;
  revert(id: number, from: RunStage, reason: string): Promise<PayRunDetail>;
  setting(): Promise<PaySetting>;
  saveSetting(s: PaySetting): Promise<PaySetting>;
  calculate(id: number): Promise<CalcResult>;
  defer?(id: number, empId: number, version: number): Promise<RunCheck[]>;
  /** 차수 금액 조정(저장만, 반영은 다시 계산). */
  adjustments?(id: number): Promise<CalcAdjustment[]>;
  saveAdjustment?(id: number, req: AdjustSave): Promise<CalcAdjustment>;
  removeAdjustment?(id: number, empId: number, itemCode: string): Promise<void>;
  results(id: number): Promise<CalcResult>;
  ledgerChoices(id: number): Promise<LedgerChoice[]>;
  compareLedger(id: number, baseId: number): Promise<LedgerComparison>;
  exportComparison(id: number, baseId: number): Promise<DownloadedFile>;
  ledger(id: number, f?: LedgerFilter): Promise<PayLedger>;
  /** 급여대장 엑셀(CSV) 내려받기. 서버가 다운로드 기록을 남긴다. */
  exportLedger(id: number, f?: LedgerFilter): Promise<DownloadedFile>;
}

export const httpPayRunApi: PayRunApi = {
  startJob: (id, operation) => call('POST', `/pay-runs/${id}/jobs/${operation}`),
  runningJobs: () => call('GET', '/pay-runs/jobs'),
  job: (id) => call('GET', `/pay-runs/jobs/${encodeURIComponent(id)}`),
  list: (from, to) => {
    const q = new URLSearchParams();
    if (from) q.set('from', from);
    if (to) q.set('to', to);
    const s = q.toString();
    return call('GET', `/pay-runs${s ? `?${s}` : ''}`);
  },
  detail: (id) => call('GET', `/pay-runs/${id}`),
  create: (req) => call('POST', '/pay-runs', req),
  update: (id, req) => call('PUT', `/pay-runs/${id}`, req),
  remove: (id) => call('DELETE', `/pay-runs/${id}`),
  reloadTargets: (id) => call('POST', `/pay-runs/${id}/targets/reload`),
  changeMode: (id, calcMode, batchId, decisions) => call('PUT', `/pay-runs/${id}/calc-mode`, { calcMode, batchId, decisions }),
  advance: (id, from) => call('POST', `/pay-runs/${id}/advance`, { from }),
  revert: (id, from, reason) => call('POST', `/pay-runs/${id}/revert`, { from, reason }),
  setting: () => call('GET', '/pay-runs/setting'),
  saveSetting: (s) => call('PUT', '/pay-runs/setting', s),
  calculate: (id) => call('POST', `/pay-runs/${id}/calculate`),
  defer: (id, empId, version) => call('POST', `/pay-runs/${id}/defer/${empId}?version=${version}`),
  adjustments: (id) => call('GET', `/pay-runs/${id}/adjustments`),
  saveAdjustment: (id, req) => call('PUT', `/pay-runs/${id}/adjustments`, req),
  removeAdjustment: (id, empId, itemCode) => call('DELETE', `/pay-runs/${id}/adjustments/${empId}/${encodeURIComponent(itemCode)}`),
  results: (id) => call('GET', `/pay-runs/${id}/results`),
  ledgerChoices: (id) => call('GET', `/pay-runs/${id}/ledger/choices`),
  compareLedger: (id, baseId) => call('GET', `/pay-runs/${id}/ledger/compare?baseId=${baseId}`),
  exportComparison: (id, baseId) => download(`/pay-runs/${id}/ledger/compare/export?baseId=${baseId}`, `pay-comparison-${id}-${baseId}.xlsx`),
  ledger: (id, f) => call('GET', `/pay-runs/${id}/ledger${ledgerQuery(f)}`),
  exportLedger: (id, f) => download(`/pay-runs/${id}/ledger/export${ledgerQuery(f)}`, `pay-ledger-${id}.csv`),
};

const STAGES: RunStage[] = ['INPUT', 'CALCULATED', 'CONFIRMED', 'PAID'];

/** 데모·테스트용. 가짜 사원(2099년)만 쓴다. 근태 연계·월 잠금은 흉내 내지 않는다(서버가 한다). */
export function createMockPayRunApi(): PayRunApi {
  let seq = 1;
  let setting: PaySetting = { startMonth: null };
  const runs: PayRunDetail[] = [];
  const calc = new Map<number, CalcResult>();
  const adjusts = new Map<number, CalcAdjustment[]>();
  const demoTargets: RunTarget[] = [
    { empId: 1, empNo: 'D0001', name: '가나다', hireDate: '2099-01-01', retireDate: null, joined: false, retired: false, onLeave: false },
    { empId: 2, empNo: 'D0002', name: '라마바', hireDate: '2099-01-01', retireDate: null, joined: false, retired: false, onLeave: true },
  ];
  const find = (id: number) => {
    const r = runs.find((x) => x.runId === id);
    if (!r) throw new ApiError(404, '급여 차수를 찾을 수 없어요');
    return r;
  };
  const withChecks = (r: PayRunDetail): PayRunDetail => {
    const checks: RunCheck[] = [];
    if (!r.targetsLoadedAt || r.targets.length === 0) checks.push({ code: 'NO_TARGETS', level: 'BLOCK', message: '대상자 명단이 비어 있어요' });
    const leave = r.targets.filter((t) => t.onLeave);
    if (leave.length > 0) checks.push({ code: 'ON_LEAVE', level: 'WARN',
      message: `휴직 기간이 겹치는 대상자가 ${leave.length}명 있어요: ${leave.map((t) => `${t.name ?? `사원 ${t.empId}`}(${t.empNo ?? ''})`).join(', ')}` });
    return structuredClone({ ...r, checks, editable: r.stage === 'INPUT', targetCount: r.targets.length });
  };
  const load = (r: PayRunDetail) => { r.targets = structuredClone(demoTargets); r.targetsLoadedAt = '2099-01-01T00:00:00'; };
  const editableOrThrow = (r: PayRunDetail) => {
    if (r.stage !== 'INPUT') throw new ApiError(409, `차수가 ${r.stage} 단계라 고칠 수 없어요. 먼저 입력 단계로 되돌려 주세요`);
  };
  const sameFrom = (r: PayRunDetail, from: RunStage) => {
    if (r.stage !== from) throw new ApiError(409, `차수 단계가 이미 ${r.stage}(으)로 바뀌었어요. 새로 불러온 뒤 다시 시도해 주세요`);
  };
  let lastJob: PayJob | undefined;
  return {
    async runningJobs() { return []; },
    async job(id) {
      if (lastJob?.jobId !== id) throw new ApiError(404, '급여 작업을 찾을 수 없어요');
      return lastJob;
    },
    async startJob(id, operation) {
      const total = find(id).targets.length;
      const step = operation === 'CONFIRM' ? '확정' : '계산';
      const job: PayJob = { jobId: String(id), runId: id, operation, step, processed: 0, total, status: 'RUNNING', error: null };
      try {
        if (operation !== 'CONFIRM') await this.calculate(id);
        if (operation !== 'RECALCULATE') await this.advance(id, operation === 'CONFIRM' ? 'CALCULATED' : 'INPUT');
        lastJob = { ...job, processed: total, status: 'DONE' };
      } catch (e) {
        lastJob = { ...job, status: 'FAILED', error: e instanceof Error ? e.message : '급여 작업에 실패했어요' };
      }
      return lastJob;
    },
    async list(from, to) {
      return runs.filter((r) => (!from || r.payMonth >= from) && (!to || r.payMonth <= to))
        .sort((a, b) => b.payMonth.localeCompare(a.payMonth) || a.runSeq - b.runSeq)
        .map((r) => ({ runId: r.runId, payMonth: r.payMonth, runSeq: r.runSeq, runKind: r.runKind, runName: r.runName, payDate: r.payDate,
          calcMode: r.calcMode, stage: r.stage, targetRule: r.targetRule ? JSON.stringify(r.targetRule) : null, targetsLoadedAt: r.targetsLoadedAt }));
    },
    async detail(id) { return withChecks(find(id)); },
    async create(req) {
      if (!setting.startMonth) throw new ApiError(409, '급여 시작 귀속월을 먼저 정해 주세요');
      const err = validatePayRun(req, setting.startMonth, true);
      if (err) throw new ApiError(400, err);
      if (req.runKind === 'REGULAR' && runs.some((r) => r.payMonth === req.payMonth && r.runKind === 'REGULAR')) {
        throw new ApiError(409, `${req.payMonth} 정기 차수가 이미 있어요`);
      }
      const r: PayRunDetail = {
        ...structuredClone(req), runId: seq++,
        runName: req.runName.trim() || autoRunName(req.payMonth, req.runKind, runs.filter((x) => x.payMonth === req.payMonth).length + 1),
        runSeq: runs.filter((x) => x.payMonth === req.payMonth).length + 1, stage: 'INPUT', stages: STAGES, editable: true,
        targetsLoadedAt: null, targetCount: 0, targets: [], checks: [], history: [],
      };
      load(r);
      runs.push(r);
      return withChecks(r);
    },
    async update(id, req) {
      const r = find(id);
      editableOrThrow(r);
      Object.assign(r, { runName: req.runName.trim(), payDate: req.payDate, targetRule: structuredClone(req.targetRule) });
      return withChecks(r);
    },
    async remove(id) {
      const r = find(id);
      editableOrThrow(r);
      runs.splice(runs.indexOf(r), 1);
    },
    async reloadTargets(id) {
      const r = find(id);
      editableOrThrow(r);
      load(r);
      calc.delete(id); // 서버처럼 대상자를 바꾸면 계산 결과도 지운다(결과 ON DELETE CASCADE)
      return withChecks(r);
    },
    async changeMode(id, calcMode, batchId) {
      const r = find(id);
      if (!CALCULABLE.includes(r.stage)) throw new ApiError(409, '확정 전 차수에서만 계산 방식을 바꿀 수 있어요');
      if (calcMode === 'EXTERNAL') {
        if (!batchId) throw new ApiError(400, '외부 묶음을 골라 주세요');
        const results = r.targets.map((t) => {
          const gross = t.empId === 1 ? 2000 : 1000;
          return { empId: t.empId, gross, taxable: gross, nontax: 0, warnings: [], deductions: [], insurances: [],
            incomeTax: 0, localTax: 0, taxBasis: '외부',
            lines: [{ itemCode: 'BASE', itemName: '기본급', amount: gross, quantity: null, taxable: gross, nontax: 0, nontaxKind: null, basis: null }] };
        });
        r.stage = 'CALCULATED';
        calc.set(id, { runId: id, stage: r.stage, calcVersion: (calc.get(id)?.calcVersion ?? 0) + 1,
          calculatedAt: '2099-01-01T00:00:00', calculatedBy: 'demo', empCount: results.length, warningCount: 0, results });
      } else if (r.calcMode === 'EXTERNAL') calc.delete(id);
      r.calcMode = calcMode;
      r.externalBatchId = batchId;
      return withChecks(r);
    },
    async advance(id, from) {
      const r = find(id);
      sameFrom(r, from);
      const i = STAGES.indexOf(r.stage);
      if (i === STAGES.length - 1) throw new ApiError(409, `이미 마지막 단계(${r.stage})예요`);
      if (r.stage === 'INPUT' && r.targets.length === 0) throw new ApiError(409, '대상자 명단이 비어 있어요');
      if (r.stage === 'INPUT' && r.runKind === 'REGULAR' && !calc.get(id)?.calcVersion) throw new ApiError(409, '아직 계산하지 않았어요. 먼저 계산해 주세요');
      r.history.push({ action: 'ADVANCE', fromStage: r.stage, toStage: STAGES[i + 1], reason: null, actorLoginId: 'demo', actedAt: '2099-01-01T00:00:00' });
      r.stage = STAGES[i + 1];
      return withChecks(r);
    },
    async revert(id, from, reason) {
      const r = find(id);
      sameFrom(r, from);
      const why = reason.trim();
      if (!why) throw new ApiError(400, '되돌리는 사유를 적어 주세요');
      const i = STAGES.indexOf(r.stage);
      if (i === 0) throw new ApiError(409, `첫 단계(${r.stage})라 되돌릴 수 없어요`);
      if (r.stage === 'PAID') throw new ApiError(409, '지급한 차수는 되돌릴 수 없어요');
      r.history.push({ action: 'REVERT', fromStage: r.stage, toStage: STAGES[i - 1], reason: why, actorLoginId: 'demo', actedAt: '2099-01-01T00:00:00' });
      r.stage = STAGES[i - 1];
      return withChecks(r);
    },
    async setting() { return { ...setting }; },
    async saveSetting(s) { setting = { ...s }; return { ...setting }; },
    async calculate(id) {
      const r = find(id);
      if (r.calcMode === 'EXTERNAL') throw new ApiError(409, '우리 계산으로 바꾼 뒤 계산해 주세요');
      if (r.runKind !== 'REGULAR') throw new ApiError(409, '상여·기타 차수의 지급 항목 계산은 아직 지원하지 않아요');
      if (!CALCULABLE.includes(r.stage)) throw new ApiError(409, `차수가 ${r.stage} 단계라 다시 계산할 수 없어요. 확정을 되돌린 뒤 계산해 주세요`);
      if (r.targets.length === 0) throw new ApiError(409, '대상자 명단이 비어 있어 계산할 수 없어요. 명단을 다시 불러와 주세요');
      // 가짜 금액(데모). 실제 계산은 서버 PayCalcEngine 이 한다.
      const results: CalcEmpResult[] = r.targets.map((t) => ({
        empId: t.empId, gross: 3_000_000, taxable: 2_800_000, nontax: 200_000,
        lines: [
          { itemCode: 'BASE', itemName: '기본급', amount: 2_800_000, quantity: null, taxable: 2_800_000, nontax: 0, nontaxKind: null, basis: '월 임금 2800000' },
          { itemCode: 'MEAL', itemName: '식대', amount: 200_000, quantity: null, taxable: 0, nontax: 200_000, nontaxKind: 'MEAL', basis: '고정 200000' },
        ],
        warnings: [
          ...(t.onLeave ? [{ itemCode: 'OT_PAY', code: 'NO_SOURCE', message: '이 항목 값의 출처가 없어요(그 달 원장 입력 없음)' }] : []),
          { itemCode: 'NIGHT_PAY', code: 'INPUT_EMPTY', message: '그 달 야간근로 입력이 없어 0으로 봤어요', note: true },
        ],
        // 4대보험 보험료는 법령 기준값(legal_rate)으로만 계산한다 — 서버 없는 데모에서는 수치를 만들지 않는다.
        insurances: [],
        // 세액도 법령 데이터(간이세액표)로만 계산한다 — 데모는 미계산으로 둔다.
        incomeTax: null, localTax: null, taxBasis: null,
        deductions: [{ itemCode: 'UNION_FEE', itemName: '노조회비', amount: 10_000, basis: '사원 고정 공제 10000원' }],
      }));
      // 차수 금액 조정(데모): 계산값 대신 정한 금액. 지급 합계·과세는 다시 맞춘다.
      for (const e of results) {
        for (const a of adjusts.get(id) ?? []) {
          if (a.empId !== e.empId) continue;
          const note = { itemCode: a.itemCode, code: 'ITEM_ADJUSTED', message: `담당자가 ${a.itemName}을(를) ${a.amount}원으로 조정했어요 · ${a.reason}`, note: true };
          const line = e.lines.find((l) => l.itemCode === a.itemCode);
          const ded = e.deductions?.find((d) => d.itemCode === a.itemCode);
          if (line) Object.assign(line, { amount: a.amount, taxable: line.nontax > 0 ? 0 : a.amount, nontax: line.nontax > 0 ? a.amount : 0, basis: `담당자 조정: ${a.reason}` });
          else if (ded) Object.assign(ded, { amount: a.amount, basis: `담당자 조정: ${a.reason}` });
          else if (a.itemCode === TAX_ADJUST_CODES.income) e.incomeTax = a.amount;
          else if (a.itemCode === TAX_ADJUST_CODES.local) e.localTax = a.amount;
          else { e.warnings.push({ itemCode: a.itemCode, code: 'ADJUST_UNUSED', message: `${a.itemName} 조정은 이 사원 계산에 그 항목이 없어 반영하지 못했어요` }); continue; }
          e.warnings.push(note);
        }
        e.gross = e.lines.reduce((n, l) => n + l.amount, 0);
        e.nontax = e.lines.reduce((n, l) => n + l.nontax, 0);
        e.taxable = e.gross - e.nontax;
      }
      calc.set(id, { runId: id, stage: r.stage, calcVersion: (calc.get(id)?.calcVersion ?? 0) + 1, calculatedAt: '2099-01-01T00:00:00',
        calculatedBy: 'demo', empCount: results.length,
        warningCount: results.reduce((n, e) => n + e.warnings.filter((w) => !w.note).length, 0), results,
        noteCount: results.reduce((n, e) => n + e.warnings.filter((w) => w.note).length, 0) });
      return structuredClone(calc.get(id)!);
    },
    async adjustments(id) { find(id); return structuredClone(adjusts.get(id) ?? []); },
    async saveAdjustment(id, req) {
      const r = find(id);
      if (r.calcMode !== 'INTERNAL' || r.runKind !== 'REGULAR' || !CALCULABLE.includes(r.stage)) {
        throw new ApiError(409, '확정 전 정기 내부 계산 차수에서만 금액을 조정할 수 있어요');
      }
      if (!r.targets.some((t) => t.empId === req.empId)) throw new ApiError(400, '이 차수 대상자가 아니에요');
      const err = validateAdjust({ amount: String(req.amount), reason: req.reason });
      if (err) throw new ApiError(400, err);
      const names: Record<string, string> = { BASE: '기본급', MEAL: '식대', UNION_FEE: '노조회비', INCOME_TAX: '소득세', LOCAL_TAX: '지방소득세' };
      const row: CalcAdjustment = { ...req, reason: req.reason.trim(), itemName: names[req.itemCode] ?? req.itemCode, createdBy: 'demo', createdAt: '2099-01-01T00:00:00' };
      adjusts.set(id, [...(adjusts.get(id) ?? []).filter((a) => !(a.empId === req.empId && a.itemCode === req.itemCode)), row]);
      return structuredClone(row);
    },
    async removeAdjustment(id, empId, itemCode) {
      const list = adjusts.get(id) ?? [];
      if (!list.some((a) => a.empId === empId && a.itemCode === itemCode)) throw new ApiError(404, '조정 기록을 찾을 수 없어요');
      adjusts.set(id, list.filter((a) => !(a.empId === empId && a.itemCode === itemCode)));
    },
    async results(id) {
      const r = find(id);
      return structuredClone(calc.get(id) ?? { runId: id, stage: r.stage, calcVersion: null, calculatedAt: null, calculatedBy: null, empCount: 0, warningCount: 0, results: [] });
    },
    // 데모에는 비교할 확정본이 보관되지 않는다.
    async ledgerChoices() { return []; },
    async compareLedger() { throw new ApiError(404, '확정 급여대장을 찾을 수 없어요'); },
    async exportComparison() { throw new ApiError(404, '확정 급여대장을 찾을 수 없어요'); },
    async ledger(id, f = {}) {
      // 데모: 계산 결과로만 만든다(확정본 보관·점검은 서버가 한다). 공제·회사 부담은 legal_rate 가 없어 만들지 않는다.
      const r = find(id);
      const c = calc.get(id);
      const columns: LedgerColumn[] = [];
      const rows: LedgerRow[] = (c?.results ?? []).filter((e) => f.empId == null || e.empId === f.empId).map((e) => {
        const t = r.targets.find((x) => x.empId === e.empId);
        const lines: LedgerLine[] = e.lines.map((l) => ({ kind: 'PAY', itemCode: l.itemCode, itemName: l.itemName, amount: l.amount, quantity: l.quantity, basis: l.basis }));
        lines.forEach((l) => { if (!columns.some((x) => x.itemCode === l.itemCode)) columns.push({ kind: l.kind, itemCode: l.itemCode, itemName: l.itemName }); });
        return { empId: e.empId, empNo: t?.empNo ?? String(e.empId), empName: t?.name ?? '—', siteName: null, deptId: null, deptName: null,
          workDays: null, workMinutes: null, overtimeMin: null, nightMin: null, holidayMin: null,
          gross: e.gross, deductionTotal: 0, net: e.gross, employerAmount: 0, prevGross: null, prevNet: null, lines };
      });
      const sum = (g: (x: LedgerRow) => number) => rows.reduce((n, x) => n + g(x), 0);
      const gross = sum((x) => x.gross);
      return { runId: id, payMonth: r.payMonth.replace('-', ''), runName: r.runName, stage: r.stage, confirmed: r.stage === 'CONFIRMED' || r.stage === 'PAID',
        confirmNo: null, confirmedAt: null, confirmedBy: null, prevRunId: null, prevPayMonth: null, columns, rows,
        totals: { empCount: rows.length, gross, deduction: 0, net: gross, employer: 0, laborCost: gross, prevGross: null, prevNet: null,
          columns: columns.map((col) => ({ ...col, amount: sum((x) => x.lines.filter((l) => l.itemCode === col.itemCode).reduce((n, l) => n + l.amount, 0)) })) },
        checks: rows.length === 0 ? [{ code: 'NO_RESULT', level: 'BLOCK', message: '계산 결과가 없어요. 먼저 계산해 주세요' }] : [] };
    },
    async exportLedger(id) {
      return { blob: new Blob(['﻿사번,성명\r\n'], { type: 'text/csv' }), filename: `pay-ledger-${id}.csv` };
    },
  };
}

export const payRunApi: PayRunApi = import.meta.env.VITE_API === 'mock' ? createMockPayRunApi() : httpPayRunApi;
