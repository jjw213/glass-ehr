/**
 * 원천세·간이지급명세서 공통 지급 자료 API (#554). 백엔드: WithholdingTaxController(`/api/withholding-tax`, 원천세 옵션 + 화면
 * withholdingTax), SimplePayStmtController(`/api/simple-pay-stmt`, 간이지급명세서 옵션 + 화면 simplePayStmt). 둘 다 PAYROLL_CLOSE.
 * 같은 확정 급여 지급 자료(CONFIRMED·PAID 차수의 최신 유효 급여대장)를 읽고, 옵션이 꺼지면 서버가 403 으로 막는다.
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 계좌·주민번호는 오지 않는다. 지급 자료 조회는 서버가 조회 기록을 남긴다.
 */
import { call } from './http';

export type PaymentBasis = 'PAY_MONTH' | 'PAY_DATE';
export const BASIS_LABEL: Record<PaymentBasis, string> = { PAY_MONTH: '귀속월', PAY_DATE: '지급일' };

export interface PaymentRow {
  runId: number; confirmNo: number; runKind: string; runName: string; calcMode: string; stage: string;
  empId: number; empNo: string; empName: string; siteCode: string; siteName: string; payMonth: string;
  payDate: string | null; paidDate: string | null; withholdDate: string | null; deemedDate: string | null; incomeKind: string;
  gross: number; nontax: number; taxable: number; incomeTax: number | null; localTax: number | null;
  mapId: number | null; payerName: string | null; payerBizNo: string | null; submitterName: string | null; submitterBizNo: string | null;
  taxPlace: string | null; reviews: string[]; error: string | null;
}
export interface PaymentTotal {
  siteCode: string | null; siteName: string | null; count: number; empCount: number; gross: number; nontax: number; taxable: number;
  incomeTax: number; localTax: number; taxUnknown: number;
}
export interface PaymentIssue { kind: 'MISSING_CONFIRM' | 'UNPAID' | string; runId: number; runName: string; payMonth: string; payDate: string | null; message: string }
export interface PaymentView {
  basis: PaymentBasis; fromMonth: string; toMonth: string; siteCode: string | null; rows: PaymentRow[];
  total: PaymentTotal; siteTotals: PaymentTotal[]; errors: PaymentIssue[]; reviews: PaymentIssue[]; blocked: boolean;
}
export interface PayerMap {
  mapId: number; siteCode: string; siteName: string; payerName: string; payerBizNo: string; submitterName: string;
  submitterBizNo: string; taxPlace: string; basis: string; effectiveFrom: string; effectiveTo: string | null;
}
export interface PayerMapSave {
  siteCode: string; payerName: string; payerBizNo: string; submitterName: string; submitterBizNo: string; taxPlace: string;
  basis: string; effectiveFrom: string; effectiveTo: string;
}
export interface Site { siteCode: string; siteName: string }

export interface PayPaymentDataApi {
  payments(q: { basis: PaymentBasis; from: string; to: string; siteCode?: string }): Promise<PaymentView>;
  maps(): Promise<PayerMap[]>;
  sites(): Promise<Site[]>;
  createMap(m: PayerMapSave): Promise<PayerMap[]>;
  updateMap(id: number, m: PayerMapSave): Promise<PayerMap[]>;
  deleteMap(id: number): Promise<PayerMap[]>;
}

const body = (m: PayerMapSave) => ({ ...m, payerBizNo: m.payerBizNo.replace(/-/g, ''), submitterBizNo: m.submitterBizNo.replace(/-/g, ''), effectiveTo: m.effectiveTo || null });

export const payPaymentDataApiAt = (base: '/api/withholding-tax' | '/api/simple-pay-stmt'): PayPaymentDataApi => ({
  payments: ({ basis, from, to, siteCode }) => {
    const p = new URLSearchParams({ basis, from, to });
    if (siteCode) p.set('siteCode', siteCode);
    return call('GET', `${base}/payments?${p.toString()}`);
  },
  maps: () => call('GET', `${base}/payer-maps`),
  sites: () => call('GET', `${base}/payer-maps/sites`),
  createMap: (m) => call('POST', `${base}/payer-maps`, body(m)),
  updateMap: (id, m) => call('PUT', `${base}/payer-maps/${id}`, body(m)),
  deleteMap: (id) => call('DELETE', `${base}/payer-maps/${id}`),
});

/** 화면 검사(서버가 다시 검사한다). 사업자등록번호는 숫자 10자리. */
export function validateMap(m: PayerMapSave): string | null {
  if (!m.siteCode) return '사업장을 골라 주세요';
  if (!m.payerName.trim()) return '지급자(원천징수의무자) 이름을 입력해 주세요';
  if (!/^\d{10}$/.test(m.payerBizNo.replace(/-/g, ''))) return '지급자 사업자등록번호는 숫자 10자리예요';
  if (!m.submitterName.trim()) return '제출자 이름을 입력해 주세요';
  if (!/^\d{10}$/.test(m.submitterBizNo.replace(/-/g, ''))) return '제출자 사업자등록번호는 숫자 10자리예요';
  if (!m.taxPlace.trim()) return '납세지를 입력해 주세요';
  if (!m.basis.trim()) return '근거를 입력해 주세요';
  if (!m.effectiveFrom) return '적용 시작일을 입력해 주세요';
  if (m.effectiveTo && m.effectiveTo < m.effectiveFrom) return '적용 종료일이 시작일보다 앞이에요';
  return null;
}
