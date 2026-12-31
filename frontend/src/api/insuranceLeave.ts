/**
 * 4대보험 휴직 처리 기간(#493). 가입은 유지하고 휴직 기간만 부과·공제가 달라지는 상태를 보험별로 둔다
 * (국민연금 납부예외, 건강보험 납입고지 유예, 고용·산재보험 근로자 휴직 등 신고). 적용 제외와 뜻이 다르다.
 * 백엔드: 사원별은 PayEmpInfoController(`/api/pay-emp-info/{empId}/insurance-leaves`), 휴직 신고 탭은
 * SocialInsuranceAdminController(`/api/social-insurance/leaves`).
 * 휴직 신고 탭은 서버가 legal_rate 로 계산한 신고 기한(reportDeadline)과 기한 지남(overdue)을 함께 준다.
 * 육아휴직 건강보험 경감은 고정 비율이 아니라(보수월액보험료 하한과의 차액) 경감 대상 표시만 한다.
 */
import { call } from './http';
import { importApiAt, type ImportApi } from './employeeImport';

export type LeaveInsurance = 'NATIONAL_PENSION' | 'HEALTH' | 'EMPLOYMENT' | 'INDUSTRIAL_ACCIDENT';
export type LeaveStatus = 'ACTIVE' | 'PROPOSED' | 'CANCELLED';

export const LEAVE_INSURANCE_LABEL: Record<LeaveInsurance, string> = {
  NATIONAL_PENSION: '국민연금', HEALTH: '건강보험', EMPLOYMENT: '고용보험', INDUSTRIAL_ACCIDENT: '산재보험',
};
/** 보험별 휴직 처리 이름(종류는 보험으로 정해진다). */
export const LEAVE_HANDLING_LABEL: Record<LeaveInsurance, string> = {
  NATIONAL_PENSION: '납부예외', HEALTH: '납입고지 유예', EMPLOYMENT: '근로자 휴직 등 신고', INDUSTRIAL_ACCIDENT: '근로자 휴직 등 신고',
};
export const LEAVE_STATUS_LABEL: Record<LeaveStatus, string> = { ACTIVE: '적용', PROPOSED: '제안(확인 전)', CANCELLED: '취소' };

/** endDate 는 마지막 날(포함), null 이면 계속. sourceApptId 가 있으면 휴직 발령에서 만든 행, edited 면 담당자가 고친 값(발령이 바꾸지 않음). */
export interface InsuranceLeave {
  leaveId: number; empId: number; empNo: string; empName: string; insurance: LeaveInsurance; leaveKind: string | null;
  startDate: string; endDate: string | null; plannedEndDate: string | null; installmentRequestDate?: string | null; reportDate: string | null; reduction: boolean;
  status: LeaveStatus; memo: string | null; sourceApptId: number | null; endedByApptId: number | null; edited: boolean;
}
/** 휴직 신고 탭 한 줄. reportDeadline 은 그날까지(포함), 법령 데이터가 없으면 null. */
export interface LeaveReportItem { leave: InsuranceLeave; reportDeadline: string | null; overdue: boolean }
export interface LeaveSave {
  insurance: LeaveInsurance; leaveKind: string; startDate: string; endDate: string; reportDate: string; installmentRequestDate?: string; reduction: boolean; memo: string;
}

export const blankLeave = (startDate: string): LeaveSave => ({
  insurance: 'NATIONAL_PENSION', leaveKind: '', startDate, endDate: '', reportDate: '', reduction: false, memo: '',
});
export const toLeaveSave = (r: InsuranceLeave): LeaveSave => ({
  insurance: r.insurance, leaveKind: r.leaveKind ?? '', startDate: r.startDate, endDate: r.endDate ?? '',
  reportDate: r.reportDate ?? '', installmentRequestDate: r.installmentRequestDate ?? '', reduction: r.reduction, memo: r.memo ?? '',
});

/** 화면 검사(서버가 다시 검사한다). 문제가 없으면 null. */
export function validateLeave(s: LeaveSave): string | null {
  if (!LEAVE_INSURANCE_LABEL[s.insurance]) return '보험을 골라 주세요';
  if (!s.startDate) return '휴직 처리 시작일을 넣어 주세요';
  if (s.endDate && s.endDate < s.startDate) return '종료일은 시작일과 같거나 뒤여야 해요';
  if (s.insurance === 'HEALTH' && s.installmentRequestDate && (!s.endDate || s.installmentRequestDate <= s.endDate)) {
    return '분납 신청일은 건강보험 휴직 종료 후 날짜로 입력해 주세요';
  }
  if (s.reduction && s.insurance !== 'HEALTH') return '경감 대상 표시는 건강보험만 할 수 있어요';
  if (s.leaveKind.trim().length > 30) return '휴직 유형은 30자까지예요';
  if (s.memo.trim().length > 200) return '메모는 200자까지예요';
  return null;
}
const leaveBody = (s: LeaveSave) => ({
  insurance: s.insurance, leaveKind: s.leaveKind.trim() || null, startDate: s.startDate, endDate: s.endDate || null,
  installmentRequestDate: s.insurance === 'HEALTH' ? s.installmentRequestDate || null : null,
  reportDate: s.reportDate || null, reduction: s.insurance === 'HEALTH' && s.reduction, memo: s.memo.trim() || null,
});

export interface InsuranceLeaveApi {
  byEmp(empId: number): Promise<InsuranceLeave[]>;
  create(empId: number, s: LeaveSave): Promise<InsuranceLeave>;
  update(leaveId: number, s: LeaveSave): Promise<InsuranceLeave>;
  remove(leaveId: number): Promise<void>;
  /** 휴직 신고 탭: pending 이면 신고일이 비고 취소되지 않은 행만 */
  list(pending: boolean): Promise<LeaveReportItem[]>;
  report(leaveIds: number[], reportDate: string): Promise<InsuranceLeave[]>;
  accept(leaveId: number): Promise<InsuranceLeave>;
  imports: ImportApi;
}

export const httpInsuranceLeaveApi: InsuranceLeaveApi = {
  byEmp: (empId) => call('GET', `/pay-emp-info/${empId}/insurance-leaves`),
  create: (empId, s) => call('POST', `/pay-emp-info/${empId}/insurance-leaves`, leaveBody(s)),
  update: (id, s) => call('PUT', `/pay-emp-info/insurance-leaves/${id}`, leaveBody(s)),
  remove: (id) => call('DELETE', `/pay-emp-info/insurance-leaves/${id}`),
  list: (pending) => call('GET', `/social-insurance/leaves?pending=${pending}`),
  report: (leaveIds, reportDate) => call('PUT', '/social-insurance/leaves/report', { leaveIds, reportDate }),
  accept: (id) => call('POST', `/social-insurance/leaves/${id}/accept`),
  imports: importApiAt('/social-insurance/leaves/import', 'insurance-leave-import-template.csv'),
};

/** 목 API(VITE_API=mock·테스트). 예시 사원은 가상 인물이다. */
export function createMockInsuranceLeaveApi(seed?: InsuranceLeave[]): InsuranceLeaveApi {
  let rows: InsuranceLeave[] = structuredClone(seed ?? (['NATIONAL_PENSION', 'HEALTH', 'EMPLOYMENT', 'INDUSTRIAL_ACCIDENT'] as LeaveInsurance[])
    .map((insurance, i) => ({
      leaveId: i + 1, empId: 1, empNo: '2015001', empName: '김예시', insurance, leaveKind: 'PARENTAL_LEAVE',
      startDate: '2026-10-01', endDate: '2027-09-30', plannedEndDate: '2027-09-30', reportDate: null, reduction: insurance === 'HEALTH',
      status: 'ACTIVE' as LeaveStatus, memo: null, sourceApptId: 1, endedByApptId: null, edited: false,
    })));
  let seq = rows.length + 1;
  const find = (id: number) => {
    const r = rows.find((x) => x.leaveId === id);
    if (!r) throw new Error('휴직 처리 기간을 찾을 수 없어요');
    return r;
  };
  const overlaps = (r: InsuranceLeave) => rows.some((x) => x.leaveId !== r.leaveId && x.empId === r.empId && x.insurance === r.insurance
    && x.status !== 'CANCELLED' && x.startDate <= (r.endDate ?? '9999-12-31') && r.startDate <= (x.endDate ?? '9999-12-31'));
  const put = (r: InsuranceLeave) => {
    if (overlaps(r)) throw new Error('같은 보험의 휴직 처리 기간이 겹쳐요');
    rows = [...rows.filter((x) => x.leaveId !== r.leaveId), r];
    return structuredClone(r);
  };
  const check = (s: LeaveSave) => { const e = validateLeave(s); if (e) throw new Error(e); return leaveBody(s); };
  return {
    byEmp: async (empId) => structuredClone(rows.filter((r) => r.empId === empId)),
    create: async (empId, s) => put({
      ...check(s), leaveId: seq++, empId, empNo: '2015001', empName: '김예시', plannedEndDate: null, status: 'ACTIVE',
      sourceApptId: null, endedByApptId: null, edited: false,
    }),
    update: async (id, s) => {
      const cur = find(id);
      return put({ ...cur, ...check(s), status: cur.status === 'PROPOSED' ? 'ACTIVE' : cur.status, edited: cur.sourceApptId != null });
    },
    remove: async (id) => { find(id); rows = rows.filter((r) => r.leaveId !== id); },
    // 목 API 는 기한을 계산하지 않는다(법령 계산은 서버). 데모에서는 기한 없음으로 보인다.
    list: async (pending) => structuredClone(rows.filter((r) => !pending || (r.reportDate == null && r.status !== 'CANCELLED'))
      .map((leave) => ({ leave, reportDeadline: null, overdue: false }))),
    report: async (ids, reportDate) => {
      if (!reportDate || ids.length === 0) throw new Error('신고일과 휴직 처리 행을 골라 주세요');
      ids.forEach(find);
      rows = rows.map((r) => (ids.includes(r.leaveId) ? { ...r, reportDate } : r));
      return structuredClone(rows.filter((r) => ids.includes(r.leaveId)));
    },
    accept: async (id) => {
      const cur = find(id);
      if (cur.status !== 'PROPOSED') throw new Error('제안 상태인 휴직 처리만 적용할 수 있어요');
      return put({ ...cur, status: 'ACTIVE' });
    },
    imports: {
      template: async () => ({ blob: new Blob(['﻿'], { type: 'text/csv' }), filename: 'insurance-leave-import-template.csv' }),
      preview: async () => ({ totalRows: 0, errorRows: 0, confirmable: false, fileErrors: ['데모에서는 가져오기를 쓸 수 없어요'], shownColumns: [], rows: [] }),
      confirm: async () => { throw new Error('데모에서는 가져오기를 쓸 수 없어요'); },
      batches: async () => [],
      undo: async () => { throw new Error('데모에서는 되돌릴 수 없어요'); },
    },
  };
}

export const insuranceLeaveApi: InsuranceLeaveApi = import.meta.env.VITE_API === 'mock'
  ? createMockInsuranceLeaveApi() : httpInsuranceLeaveApi;
