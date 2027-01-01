/**
 * 급여 차수 › 외부 결과 대조 API(#423). 백엔드: PayExtResultController(`/api/pay-runs`, PAYROLL_CLOSE).
 * 기존 급여시스템이 계산한 결과(가로형 CSV: 사번 + 항목 열)를 올려 우리 계산과 대조만 한다. 우리 급여대장은 바꾸지 않는다.
 * 금액은 대조표에만 있고 서버가 보인 사원마다 조회 로그를 남긴다.
 */
import type { InsuranceKind } from './payEmpInfo';
import { call } from './http';
import { ApiError } from './types';
import { download, upload, type DownloadedFile } from './employeeImport';

export type ItemKind = 'PAY' | 'DEDUCT';
export interface ExtTarget { itemCode: string; itemName: string; kind: ItemKind }
export interface ExtItemMap { extCode: string; itemCode: string | null; ignore: boolean; updatedBy: string; updatedAt: string }
export interface ExtMapSave { extCode: string; itemCode: string | null; ignore: boolean }
export interface ExtColumn { extCode: string; itemCode: string | null; itemName: string | null; ignore: boolean; mapped: boolean }
export interface ExtPreview {
  empCount: number; columns: ExtColumn[]; unmapped: string[]; errors: { rowNo: number; message: string }[];
  errorCount: number; confirmable: boolean;
}
export interface ExtBatch { batchId: number; runId: number; fileName: string | null; empCount: number; createdBy: string; createdAt: string }
export type Side = 'BOTH' | 'EXT_ONLY' | 'OURS_ONLY';
export type CellStatus = 'SAME' | 'ALLOWED' | 'DIFF';
export interface ReconCell {
  empId: number; empNo: string; empName: string; itemCode: string; itemName: string; kind: ItemKind | null;
  ext: number | null; ours: number | null; diff: number; side: Side; status: CellStatus;
}
export interface ReconEmp { empId: number; empNo: string; empName: string; side: Side; diffCount: number }
export interface ReconItemTotal { itemCode: string; itemName: string; kind: ItemKind | null; ext: number; ours: number; diff: number; diffCount: number }
export interface ExtInstallment {
  sourceId: number; referenceNo: string; empId: number; insurance: InsuranceKind; payer: 'EMPLOYEE' | 'EMPLOYER';
  installmentNo: number; amount: number;
}
export type InstallmentDecision = Pick<ExtInstallment, 'sourceId' | 'installmentNo' | 'amount'> & { included: boolean };
export interface ExtRecon {
  installments?: ExtInstallment[];
  runId: number; batch: ExtBatch | null; tolerance: number; calculated: boolean;
  summary: { empCount: number; diffCount: number; allowedCount: number; extOnlyEmps: number; oursOnlyEmps: number };
  items: ReconItemTotal[]; emps: ReconEmp[]; cells: ReconCell[];
}

/** '차이 있는 것만 보기'에 들어가는 칸: 금액이 다르거나(허용 포함) 한쪽에만 있다(서버 isDifferent 와 같다). */
export const isDifferent = (c: Pick<ReconCell, 'status' | 'side'>) => c.status !== 'SAME' || c.side !== 'BOTH';
export const STATUS_LABEL: Record<CellStatus, string> = { SAME: '같음', ALLOWED: '허용', DIFF: '차이' };
export const SIDE_LABEL: Record<Side, string> = { BOTH: '', EXT_ONLY: '외부에만 있음', OURS_ONLY: '우리 계산에만 있음' };

export interface PayExtResultApi {
  targets(): Promise<ExtTarget[]>;
  maps(): Promise<ExtItemMap[]>;
  saveMap(req: ExtMapSave): Promise<ExtItemMap[]>;
  removeMap(extCode: string): Promise<ExtItemMap[]>;
  preview(runId: number, file: File): Promise<ExtPreview>;
  upload(runId: number, file: File): Promise<ExtBatch>;
  batches(runId: number): Promise<ExtBatch[]>;
  recon(runId: number, batchId?: number): Promise<ExtRecon>;
  /** 대조표 CSV. 서버가 다운로드 기록을 남긴다. */
  exportRecon(runId: number, batchId: number | undefined, diffOnly: boolean): Promise<DownloadedFile>;
}

const batchQuery = (batchId?: number, extra: Record<string, string> = {}) => {
  const q = new URLSearchParams(extra);
  if (batchId != null) q.set('batchId', String(batchId));
  const s = q.toString();
  return s ? `?${s}` : '';
};

export const httpPayExtResultApi: PayExtResultApi = {
  targets: () => call('GET', '/pay-runs/ext-maps/targets'),
  maps: () => call('GET', '/pay-runs/ext-maps'),
  saveMap: (req) => call('PUT', '/pay-runs/ext-maps', req),
  removeMap: (extCode) => call('DELETE', `/pay-runs/ext-maps?extCode=${encodeURIComponent(extCode)}`),
  preview: (runId, file) => upload(`/pay-runs/${runId}/ext-results/preview`, file),
  upload: (runId, file) => upload(`/pay-runs/${runId}/ext-results`, file),
  batches: (runId) => call('GET', `/pay-runs/${runId}/ext-results`),
  recon: (runId, batchId) => call('GET', `/pay-runs/${runId}/ext-results/reconciliation${batchQuery(batchId)}`),
  exportRecon: (runId, batchId, diffOnly) => download(
    `/pay-runs/${runId}/ext-results/reconciliation/export${batchQuery(batchId, { diffOnly: String(diffOnly) })}`,
    `pay-ext-recon-${runId}.csv`),
};

/** 데모·테스트용. 가짜 사원(D0001·D0002)과 가짜 금액만 쓴다. 파일 내용은 읽지 않고 매핑만 흉내 낸다. */
export function createMockPayExtResultApi(): PayExtResultApi {
  const targets: ExtTarget[] = [
    { itemCode: 'BASE', itemName: '기본급', kind: 'PAY' }, { itemCode: 'MEAL', itemName: '식대', kind: 'PAY' },
    { itemCode: 'SYS.INCOME_TAX', itemName: '소득세', kind: 'DEDUCT' },
  ];
  let maps: ExtItemMap[] = [{ extCode: '기본급', itemCode: 'BASE', ignore: false, updatedBy: 'demo', updatedAt: '2099-01-01T00:00:00' }];
  const batches: ExtBatch[] = [];
  const now = () => '2099-01-02T09:00:00';
  const columns = () => ['기본급', '식대'].map((extCode): ExtColumn => {
    const m = maps.find((x) => x.extCode === extCode);
    return { extCode, itemCode: m?.itemCode ?? null, itemName: targets.find((t) => t.itemCode === m?.itemCode)?.itemName ?? null,
      ignore: m?.ignore ?? false, mapped: !!m };
  });
  const preview = (): ExtPreview => {
    const unmapped = columns().filter((c) => !c.mapped).map((c) => c.extCode);
    return { empCount: 2, columns: columns(), unmapped, errors: [], errorCount: 0, confirmable: unmapped.length === 0 };
  };
  return {
    async targets() { return structuredClone(targets); },
    async maps() { return structuredClone(maps); },
    async saveMap(req) {
      maps = [...maps.filter((m) => m.extCode !== req.extCode),
        { extCode: req.extCode, itemCode: req.ignore ? null : req.itemCode, ignore: req.ignore, updatedBy: 'demo', updatedAt: now() }]
        .sort((a, b) => a.extCode.localeCompare(b.extCode));
      return structuredClone(maps);
    },
    async removeMap(extCode) { maps = maps.filter((m) => m.extCode !== extCode); return structuredClone(maps); },
    async preview() { return preview(); },
    async upload(runId, file) {
      const p = preview();
      if (p.unmapped.length > 0) throw new ApiError(409, `매핑 안 된 외부 항목이 있어 저장할 수 없어요: ${p.unmapped.join(', ')}`);
      const b: ExtBatch = { batchId: batches.length + 1, runId, fileName: file.name, empCount: 2, createdBy: 'demo', createdAt: now() };
      batches.unshift(b);
      return structuredClone(b);
    },
    async batches(runId) { return structuredClone(batches.filter((b) => b.runId === runId)); },
    async recon(runId, batchId) {
      const batch = batchId != null ? batches.find((b) => b.batchId === batchId && b.runId === runId) : batches.find((b) => b.runId === runId);
      if (batchId != null && !batch) throw new ApiError(404, '가져온 외부 결과를 찾을 수 없어요');
      const empty = { empCount: 0, diffCount: 0, allowedCount: 0, extOnlyEmps: 0, oursOnlyEmps: 0 };
      if (!batch) return { runId, batch: null, tolerance: 0, calculated: false, summary: empty, items: [], emps: [], cells: [] };
      const cells: ReconCell[] = [
        { empId: 1, empNo: 'D0001', empName: '가나다', itemCode: 'BASE', itemName: '기본급', kind: 'PAY', ext: 2000, ours: 2000, diff: 0, side: 'BOTH', status: 'SAME' },
        { empId: 2, empNo: 'D0002', empName: '라마바', itemCode: 'BASE', itemName: '기본급', kind: 'PAY', ext: 1000, ours: 900, diff: 100, side: 'BOTH', status: 'DIFF' },
      ];
      return { runId, batch: structuredClone(batch), tolerance: 0, calculated: true,
        summary: { empCount: 2, diffCount: 1, allowedCount: 0, extOnlyEmps: 0, oursOnlyEmps: 0 },
        items: [{ itemCode: 'BASE', itemName: '기본급', kind: 'PAY', ext: 3000, ours: 2900, diff: 100, diffCount: 1 }],
        emps: [{ empId: 1, empNo: 'D0001', empName: '가나다', side: 'BOTH', diffCount: 0 }, { empId: 2, empNo: 'D0002', empName: '라마바', side: 'BOTH', diffCount: 1 }],
        cells };
    },
    async exportRecon(runId) {
      return { blob: new Blob(['﻿사번,이름,항목\r\n'], { type: 'text/csv' }), filename: `pay-ext-recon-${runId}.csv` };
    },
  };
}

export const payExtResultApi: PayExtResultApi = import.meta.env.VITE_API === 'mock' ? createMockPayExtResultApi() : httpPayExtResultApi;
