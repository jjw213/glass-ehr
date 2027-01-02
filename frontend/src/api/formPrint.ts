/**
 * 원천세·간이지급명세서 서식 출력·출력 이력·접수 근거 API (#557). 백엔드: FormPrintService
 * (`/api/withholding-tax/reports/{id}/forms|print|receipt`, `/api/simple-pay-stmt/statements/{id}/forms|print|receipt`).
 * 내부 검토본(REVIEW)은 가림·제출 불가 표시. 공식 인쇄본(OFFICIAL)은 승인된 판본 + 마감본에서만.
 * 출력물은 응답으로만 받고 서버에 파일로 남지 않는다. 홈택스 접수번호·접수일은 사람이 입력한다. 법인은 세션에서만.
 */
import { call } from './http';
import { downloadPost, type DownloadedFile } from './employeeImport';

export type FormDocKind = 'WHT' | 'SPS';
export type PrintPurpose = 'REVIEW' | 'OFFICIAL';
export const PURPOSE_LABEL: Record<PrintPurpose, string> = { REVIEW: '내부 검토본', OFFICIAL: '공식 인쇄본' };

export interface EditionView { code: string; title: string; revision: string; purpose: PrintPurpose; approved: boolean; blockReason: string | null }
export interface PrintLog {
  logId: number; printId: number | null; versionNo: number; purpose: PrintPurpose; editionCode: string; reprint: boolean;
  success: boolean; failReason: string | null; printedBy: string; printedAt: string;
}
export interface Receipt {
  receiptId: number; receiptNo: string; receiptDate: string; note: string | null; createdBy: string; createdAt: string;
  updatedBy: string | null; updatedAt: string | null;
}
export interface Forms {
  docKind: FormDocKind; docId: number; versionNo: number; status: string; editions: EditionView[]; officialAllowed: boolean;
  officialBlockReason: string | null; logs: PrintLog[]; receipt: Receipt | null;
}
export interface ReceiptSave { receiptNo: string; receiptDate: string; note: string }

export interface FormPrintApi {
  forms(id: number): Promise<Forms>;
  print(id: number, purpose: PrintPurpose): Promise<DownloadedFile>;
  saveReceipt(id: number, r: ReceiptSave): Promise<Forms>;
  deleteReceipt(id: number): Promise<Forms>;
}

const BASE: Record<FormDocKind, string> = { WHT: '/withholding-tax/reports', SPS: '/simple-pay-stmt/statements' };

export const formPrintApi = (kind: FormDocKind): FormPrintApi => {
  const b = BASE[kind];
  return {
    forms: (id) => call('GET', `${b}/${id}/forms`),
    print: (id, purpose) => downloadPost(`${b}/${id}/print`, { purpose }, `${kind.toLowerCase()}-${id}-${purpose.toLowerCase()}.pdf`),
    saveReceipt: (id, r) => call('PUT', `${b}/${id}/receipt`, { receiptNo: r.receiptNo.trim(), receiptDate: r.receiptDate, note: r.note.trim() || null }),
    deleteReceipt: (id) => call('DELETE', `${b}/${id}/receipt`),
  };
};

/** 접수 근거 입력 검사(서버도 다시 검사). today: yyyy-MM-dd */
export function validateReceipt(r: ReceiptSave, today: string): string | null {
  const no = r.receiptNo.trim();
  if (!no || !r.receiptDate) return '홈택스 접수번호와 접수일을 입력해 주세요';
  if (no.length > 40 || /\s/.test(no)) return '접수번호는 공백 없이 40자 안이에요';
  if (r.receiptDate > today) return '접수일은 오늘 이후로 적을 수 없어요';
  if (r.note.trim().length > 500) return '메모는 500자 안이에요';
  return null;
}
