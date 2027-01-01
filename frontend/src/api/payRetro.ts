/**
 * 급여 차수 › 임금 인상 소급 API(#511). 백엔드: PayRetroController(`/api/pay-runs`, PAYROLL_CLOSE).
 * 확정본은 건드리지 않고 모의 계산으로 차액을 보여 주며, 반영하면 원래 귀속월별 RETRO 원장 행을 이 차수 지급월에 넣는다.
 * 금액 응답은 서버가 사원마다 조회 로그를 남긴다.
 */
import { call } from './http';
import { ApiError } from './types';

export type RetroWageType = 'MONTHLY' | 'ANNUAL';
export const RETRO_WAGE_LABEL: Record<RetroWageType, string> = { MONTHLY: '월급', ANNUAL: '연봉' };

export interface RetroEmpWage { empId: number; wageType: RetroWageType; amount: number }
/** effectiveFrom = 인상 적용일(매월 1일, YYYY-MM-DD), toMonth = 재산정할 마지막 원래 귀속월(YYYY-MM). */
export interface RetroRequest { effectiveFrom: string; toMonth: string; employees: RetroEmpWage[]; reason?: string }
export interface RetroItemDiff {
  itemCode: string; itemName: string; paid: number; recalculated: number; diff: number; diffTaxable: number; diffNontax: number;
  nontaxKind: string | null;
}
export interface RetroEmpMonth {
  empId: number; origMonth: string; origRunId: number; wageType: RetroWageType; wageAmount: number; items: RetroItemDiff[];
  taxableDiff: number; nontaxDiff: number; incomeTaxBefore: number; incomeTaxAfter: number; incomeTaxDiff: number; localTaxDiff: number;
}
export interface RetroPreview {
  runId: number; rows: RetroEmpMonth[]; blockers: string[]; notes: string[]; totalPay: number; totalIncomeTax: number; totalLocalTax: number;
}
export interface RetroSetting { taxableItem: string | null; nontaxItem: string | null }
export interface RetroItemOption { itemCode: string; itemName: string; taxType: string }
export interface RetroBatch {
  batchId: number; effectiveFrom: string; toMonth: string; reason: string; status: 'APPLIED' | 'CANCELED'; createdBy: string;
  createdAt: string; rows: RetroEmpMonth[];
}

export interface PayRetroApi {
  setting(): Promise<RetroSetting>;
  settingItems(): Promise<RetroItemOption[]>;
  saveSetting(req: RetroSetting): Promise<RetroSetting>;
  preview(runId: number, req: RetroRequest): Promise<RetroPreview>;
  apply(runId: number, req: RetroRequest): Promise<RetroBatch>;
  batches(runId: number): Promise<RetroBatch[]>;
  cancel(runId: number, batchId: number, reason: string): Promise<RetroBatch>;
}

export const httpPayRetroApi: PayRetroApi = {
  setting: () => call('GET', '/pay-runs/retro-setting'),
  settingItems: () => call('GET', '/pay-runs/retro-setting/items'),
  saveSetting: (req) => call('PUT', '/pay-runs/retro-setting', req),
  preview: (runId, req) => call('POST', `/pay-runs/${runId}/retro/preview`, req),
  apply: (runId, req) => call('POST', `/pay-runs/${runId}/retro`, req),
  batches: (runId) => call('GET', `/pay-runs/${runId}/retro`),
  cancel: (runId, batchId, reason) => call('POST', `/pay-runs/${runId}/retro/${batchId}/cancel`, { reason }),
};

/** 데모·테스트용. 가짜 금액만 쓰고 세액은 흉내만 낸다(실제 계산은 서버). */
export function createMockPayRetroApi(): PayRetroApi {
  let setting: RetroSetting = { taxableItem: null, nontaxItem: null };
  const options: RetroItemOption[] = [
    { itemCode: 'RETRO_T', itemName: '소급분(과세)', taxType: 'TAXABLE' },
    { itemCode: 'RETRO_N', itemName: '소급분(비과세)', taxType: 'NONTAX' },
  ];
  const batches: RetroBatch[] = [];
  const compute = (runId: number, req: RetroRequest): RetroPreview => {
    const blockers: string[] = [];
    if (!setting.taxableItem || !setting.nontaxItem) blockers.push('소급분(과세)·소급분(비과세) 원장 항목을 먼저 지정해 주세요');
    const rows = req.employees.map((e): RetroEmpMonth => ({
      empId: e.empId, origMonth: req.toMonth.replace('-', ''), origRunId: 1, wageType: e.wageType, wageAmount: e.amount,
      items: [{ itemCode: 'BASE', itemName: '기본급', paid: 3_000_000, recalculated: 3_100_000, diff: 100_000, diffTaxable: 100_000, diffNontax: 0, nontaxKind: null }],
      taxableDiff: 100_000, nontaxDiff: 0, incomeTaxBefore: 50_000, incomeTaxAfter: 54_000, incomeTaxDiff: 4_000, localTaxDiff: 400,
    }));
    return { runId, rows, blockers, notes: [], totalPay: rows.length * 100_000, totalIncomeTax: rows.length * 4_000, totalLocalTax: rows.length * 400 };
  };
  return {
    async setting() { return { ...setting }; },
    async settingItems() { return structuredClone(options); },
    async saveSetting(req) {
      if (!req.taxableItem || !req.nontaxItem || req.taxableItem === req.nontaxItem) throw new ApiError(400, '소급분(과세)·소급분(비과세) 항목을 서로 다르게 골라 주세요');
      setting = { ...req };
      return { ...setting };
    },
    async preview(runId, req) { return compute(runId, req); },
    async apply(runId, req) {
      const p = compute(runId, req);
      if (!req.reason?.trim()) throw new ApiError(400, '반영 근거를 적어 주세요');
      if (p.blockers.length > 0) throw new ApiError(409, `소급 반영을 막는 항목이 있어요: ${p.blockers.join(' / ')}`);
      const b: RetroBatch = { batchId: batches.length + 1, effectiveFrom: req.effectiveFrom, toMonth: req.toMonth.replace('-', ''),
        reason: req.reason.trim(), status: 'APPLIED', createdBy: 'demo', createdAt: '2099-01-02T09:00:00', rows: p.rows };
      batches.unshift(b);
      return structuredClone(b);
    },
    async batches() { return structuredClone(batches); },
    async cancel(_runId, batchId) {
      const b = batches.find((x) => x.batchId === batchId);
      if (!b) throw new ApiError(404, '소급 반영 건을 찾을 수 없어요');
      if (b.status !== 'APPLIED') throw new ApiError(409, '이미 취소된 소급 반영이에요');
      b.status = 'CANCELED';
      return structuredClone(b);
    },
  };
}

export const payRetroApi: PayRetroApi = import.meta.env.VITE_API === 'mock' ? createMockPayRetroApi() : httpPayRetroApi;
