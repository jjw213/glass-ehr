/**
 * 임금명세서 API (#421). 백엔드: PaySlipController.
 * - 담당자(급여 차수, PAYROLL_CLOSE): `/api/pay-runs/{id}/slips` 공개 상태·기재사항 점검·열람 현황, `…/slips/publish` 공개(POST)·취소(DELETE)
 * - 직원 본인: `/api/me/payslips` 목록(금액 없음), `/api/me/payslips/{runId}` 한 건(열람 기록), `…/pdf`
 * 본인 API 는 다른 사람·공개 전·취소된 명세서를 모두 404 로 답한다. 금액은 원 단위 정수, 시간은 분.
 */
import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';
import type { RunKind, RunStage } from './payRuns';

export interface MyPayslipItem { runId: number; payMonth: string; runKind: RunKind; runName: string; payDate: string }
export interface SlipLine { name: string; amount: number; quantity: number | null; basis: string | null }
export interface MyPayslip {
  runId: number; payMonth: string; runKind: RunKind; runName: string; payDate: string;
  empNo: string; empName: string; deptName: string | null;
  workDays: number | null; workMinutes: number | null; overtimeMin: number | null; nightMin: number | null; holidayMin: number | null;
  trend: { payMonth: string; runId: number; net: number }[];
  pays: SlipLine[]; deducts: SlipLine[]; gross: number; deductionTotal: number; net: number;
}

export interface SlipCheck { code: string; message: string; count: number }
export interface SlipPublish {
  confirmNo: number; publishAt: string; publishedBy: string; publishedAt: string;
  canceledBy: string | null; canceledAt: string | null; active: boolean; current: boolean; visible: boolean;
}
export interface SlipViewRow {
  empId: number; empNo: string; empName: string; deptName: string | null;
  firstViewedAt: string | null; lastViewedAt: string | null; viewCount: number;
}
export interface SlipStatus {
  runId: number; stage: RunStage; publishable: boolean; confirmNo: number | null; publish: SlipPublish | null;
  checks: SlipCheck[]; empCount: number; viewedCount: number; views: SlipViewRow[];
}

export interface PayslipApi {
  mine(): Promise<MyPayslipItem[]>;
  get(runId: number): Promise<MyPayslip>;
  pdf(runId: number): Promise<DownloadedFile>;
  status(runId: number): Promise<SlipStatus>;
  /** publishAt: 'YYYY-MM-DDTHH:mm'(Asia/Seoul) 또는 null(지금). acknowledged: 빠진 기재사항을 확인했음. */
  publish(runId: number, publishAt: string | null, acknowledged: boolean): Promise<SlipStatus>;
  cancel(runId: number): Promise<SlipStatus>;
}

export const httpPayslipApi: PayslipApi = {
  mine: () => call('GET', '/me/payslips'),
  get: (runId) => call('GET', `/me/payslips/${runId}`),
  pdf: (runId) => download(`/me/payslips/${runId}/pdf`, `payslip-${runId}.pdf`),
  status: (runId) => call('GET', `/pay-runs/${runId}/slips`),
  publish: (runId, publishAt, acknowledged) => call('POST', `/pay-runs/${runId}/slips/publish`, { publishAt, acknowledged }),
  cancel: (runId) => call('DELETE', `/pay-runs/${runId}/slips/publish`),
};

/** 데모 모드: 직원 화면은 데모 샘플(useData().payslips)을 쓰므로 여기서는 비어 있는 값만 준다. */
const mockStatus = (runId: number): SlipStatus => ({
  runId, stage: 'CONFIRMED', publishable: false, confirmNo: null, publish: null, checks: [], empCount: 0, viewedCount: 0, views: [],
});
const mockPayslipApi: PayslipApi = {
  mine: async () => [],
  get: async () => { throw new Error('데모에서는 명세서를 열 수 없어요'); },
  pdf: async () => { throw new Error('데모에서는 PDF 를 지원하지 않아요'); },
  status: async (runId) => mockStatus(runId),
  publish: async (runId) => mockStatus(runId),
  cancel: async (runId) => mockStatus(runId),
};

export const payslipApi: PayslipApi = import.meta.env.VITE_API === 'mock' ? mockPayslipApi : httpPayslipApi;

/** '2099-03' → '2099년 3월' */
export const monthLabel = (ym: string) => `${ym.slice(0, 4)}년 ${Number(ym.slice(5, 7))}월`;

/** 분 → '160시간 30분' */
export const hoursLabel = (min: number | null) =>
  min == null ? '-' : `${Math.floor(min / 60)}시간${min % 60 ? ` ${min % 60}분` : ''}`;
