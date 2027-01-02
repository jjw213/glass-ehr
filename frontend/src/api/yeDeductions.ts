/**
 * 연말정산 공제 자료·증빙 (#564). 백엔드: YeDeductionController.
 * 본인 `/api/me/year-end-settlement/{year}` (세션 사원만), 관리자 대리 등록 `/api/year-end-settlement/targets/{targetId}`,
 * 항목별 일괄 등록 `/api/year-end-settlement/deductions/import`. 법인·사원은 세션에서만(요청에 넣지 않는다).
 */
import { call } from './http';
import { download, importApiAt, upload, type DownloadedFile, type ImportApi } from './employeeImport';

export type Category = 'INSURANCE' | 'HOUSING' | 'SAVINGS' | 'CARD' | 'PENSION' | 'MEDICAL' | 'EDUCATION' | 'DONATION' | 'TAX_CREDIT';
export type Relation = 'SPOUSE' | 'LINEAL_ASC' | 'LINEAL_DESC' | 'SIBLING' | 'RECIPIENT' | 'FOSTER_CHILD';

export const CATEGORY_LABEL: Record<Category, string> = {
  INSURANCE: '보험료', HOUSING: '주택자금', SAVINGS: '저축', CARD: '신용카드 등', PENSION: '연금계좌', MEDICAL: '의료비',
  EDUCATION: '교육비', DONATION: '기부금', TAX_CREDIT: '세액감면·기타',
};
/** 세부 구분(서버 YeDeductionService.KINDS 와 같은 순서). */
export const KIND_LABEL: Record<Category, Record<string, string>> = {
  INSURANCE: { GENERAL: '일반 보장성', DISABLED: '장애인전용 보장성' },
  HOUSING: { LEASE_LOAN: '주택임차차입금 원리금', MORTGAGE: '장기주택저당차입금 이자', RENT: '월세액' },
  SAVINGS: { HOUSING_SUBSCRIPTION: '주택마련저축', OTHER: '기타 저축' },
  CARD: { CREDIT: '신용카드', DEBIT: '직불·선불카드', CASH_RECEIPT: '현금영수증', MARKET: '전통시장', TRANSIT: '대중교통', CULTURE: '도서·공연 등' },
  PENSION: { PENSION_SAVINGS: '연금저축', RETIREMENT_PENSION: '퇴직연금', ISA_TRANSFER: 'ISA 만기 전환' },
  MEDICAL: { GENERAL: '일반 의료비', SPECIAL: '본인·65세 이상·장애인 등', INFERTILITY: '난임시술비', PRETERM: '미숙아·선천성이상아' },
  EDUCATION: { SELF: '본인', SCHOOL: '취학 전·초중고', COLLEGE: '대학생', DISABLED: '장애인 특수교육' },
  DONATION: { POLITICAL: '정치자금', HOMETOWN: '고향사랑', SPECIAL: '특례', GENERAL: '일반', RELIGIOUS: '종교단체' },
  TAX_CREDIT: { REDUCTION: '세액감면', OTHER_CREDIT: '기타 세액공제' },
};
export const RELATION_LABEL: Record<Relation, string> = {
  SPOUSE: '배우자', LINEAL_ASC: '직계존속', LINEAL_DESC: '직계비속', SIBLING: '형제자매', RECIPIENT: '수급자', FOSTER_CHILD: '위탁아동',
};

export interface Dependent {
  depId: number; targetId: number; relation: Relation; name: string; birthDate: string;
  basic: boolean; disabled: boolean; woman: boolean; singleParent: boolean; inputSource: string;
}
export interface Deduction {
  dedId: number; targetId: number; category: Category; itemKind: string; depId: number | null; payeeName: string;
  payeeBizNo: string | null; paidFrom: string; paidTo: string; amount: number; donationYear: number | null;
  evidenceId: number | null; inputSource: string; distinctReason: string | null; memo: string | null;
}
export interface Evidence {
  evidenceId: number; targetId: number; issuerName: string; docNo: string | null; totalAmount: number; fileName: string;
  contentType: string; sha256: string; allocated: number; createdBy: string; createdAt: string;
}
export interface Warning { code: string; level: 'ERROR' | 'WARN'; message: string; refType: string | null; refId: number | null }
export interface Sheet {
  targetId: number; year: number; empId: number; empNo: string; empName: string; stage: string; editable: boolean;
  dependents: Dependent[]; deductions: Deduction[]; evidences: Evidence[]; warnings: Warning[];
}
export interface Hist {
  histId: number; entity: string; entityId: number; action: string; beforeText: string | null; afterText: string | null;
  reason: string | null; actedBy: string; actedAt: string;
}
export interface DependentSave {
  relation: Relation; name: string; birthDate: string; basic: boolean; disabled: boolean; woman: boolean; singleParent: boolean;
}
export interface DeductionSave {
  category: Category; itemKind: string; depId: number | null; payeeName: string; payeeBizNo: string | null;
  paidFrom: string; paidTo: string; amount: number; donationYear: number | null; evidenceId: number | null; memo: string | null;
}
export interface EvidenceSave { file: File; issuerName: string; docNo: string; totalAmount: number }

/** 한 정산(본인 또는 관리자가 고른 대상)의 공제 자료 API. */
export interface YeDeductionApi {
  sheet(): Promise<Sheet>;
  history(): Promise<Hist[]>;
  addDependent(d: DependentSave): Promise<Dependent>;
  updateDependent(depId: number, d: DependentSave): Promise<Dependent>;
  deleteDependent(depId: number): Promise<void>;
  addDeduction(d: DeductionSave): Promise<Deduction>;
  updateDeduction(dedId: number, d: DeductionSave): Promise<Deduction>;
  deleteDeduction(dedId: number): Promise<void>;
  distinct(dedId: number, reason: string): Promise<Deduction>;
  addEvidence(e: EvidenceSave): Promise<Evidence>;
  deleteEvidence(evidenceId: number): Promise<void>;
  evidenceFile(evidenceId: number): Promise<DownloadedFile>;
}

function apiAt(base: string, sheetPath: string): YeDeductionApi {
  return {
    sheet: () => call('GET', base + sheetPath),
    history: () => call('GET', `${base}/history`),
    addDependent: (d) => call('POST', `${base}/dependents`, d),
    updateDependent: (id, d) => call('PUT', `${base}/dependents/${id}`, d),
    deleteDependent: (id) => call('DELETE', `${base}/dependents/${id}`),
    addDeduction: (d) => call('POST', `${base}/deductions`, d),
    updateDeduction: (id, d) => call('PUT', `${base}/deductions/${id}`, d),
    deleteDeduction: (id) => call('DELETE', `${base}/deductions/${id}`),
    distinct: (id, reason) => call('PUT', `${base}/deductions/${id}/distinct`, { reason }),
    addEvidence: (e) => upload(`${base}/evidences`, e.file,
      { issuerName: e.issuerName, docNo: e.docNo, totalAmount: String(e.totalAmount) }),
    deleteEvidence: (id) => call('DELETE', `${base}/evidences/${id}`),
    evidenceFile: (id) => download(`${base}/evidences/${id}/file`, 'evidence'),
  };
}

/** 본인 정산(세션 사원). */
export const myYeDeductionApi = (year: number) => apiAt(`/me/year-end-settlement/${year}`, '');
/** 관리자 대리 등록(세션 법인의 정산 대상). */
export const adminYeDeductionApi = (targetId: number) => apiAt(`/year-end-settlement/targets/${targetId}`, '/sheet');
/** 항목별 일괄 등록(관리자). */
export const yeDeductionImportApi: ImportApi = importApiAt('/year-end-settlement/deductions/import', 'ye-deduction-import-template.csv');
