/**
 * 휴직 종류별 급여 지급률 API(#571). 백엔드: PayLeaveRateController(`/api/pay-leave-rates`, PAYROLL_CLOSE + 화면 payItems).
 * 급여 계산은 휴직 날마다 그날 유효한 규칙을 찾아 그 날들을 월 금액 × 지급률로 준다(입퇴사 일할·#494 휴직 처리 뒤, 원 미만 한 번 절사).
 * 지급률은 회사가 정하는 값(법정 수치 아님). 규칙이 없으면 #494 처리(육아휴직 무급) 그대로다.
 */
import { call } from './http';
import { ApiError } from './types';

export interface LeaveRate {
  ruleId: number; leaveTypeCode: string; leaveTypeName: string; itemCode: string; ratePct: number;
  effectiveFrom: string; effectiveTo: string | null; memo: string | null;
}
export type LeaveRateSave = Pick<LeaveRate, 'leaveTypeCode' | 'itemCode' | 'ratePct' | 'effectiveFrom' | 'effectiveTo' | 'memo'>;
/** 휴직 유형 공통코드(인사 모듈). parental = 육아휴직 처리방식(#494 무급). */
export interface LeaveType { code: string; name: string; parental: boolean }
export interface LeaveRateOverview { rules: LeaveRate[]; leaveTypes: LeaveType[] }

export interface LeaveRateApi {
  list(): Promise<LeaveRateOverview>;
  create(req: LeaveRateSave): Promise<LeaveRate>;
  update(id: number, req: LeaveRateSave): Promise<LeaveRate>;
  remove(id: number): Promise<void>;
}

export const httpLeaveRateApi: LeaveRateApi = {
  list: () => call('GET', '/pay-leave-rates'),
  create: (req) => call('POST', '/pay-leave-rates', req),
  update: (id, req) => call('PUT', `/pay-leave-rates/${id}`, req),
  remove: (id) => call('DELETE', `/pay-leave-rates/${id}`),
};

/** 지급률 대상 계산 방식(서버 PayLeaveRateService.METHODS — 월 금액을 일할하는 지급 항목). */
export const LEAVE_RATE_METHODS = ['WAGE', 'FIXED', 'FORMULA'] as const;

/** 저장 전 검사(서버와 같은 기준, 항목 방식·겹침·확정 월은 서버가 본다). 통과하면 null, 아니면 문구. */
export function validateLeaveRate(f: LeaveRateSave): string | null {
  if (!f.leaveTypeCode) return '휴직 유형을 골라 주세요';
  if (!f.itemCode) return '급여항목을 골라 주세요';
  if (!Number.isFinite(f.ratePct) || f.ratePct < 0 || f.ratePct > 100 || !/^\d+(\.\d{1,2})?$/.test(String(f.ratePct))) {
    return '지급률은 0~100%, 소수 둘째 자리까지 써 주세요';
  }
  if (!f.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (f.effectiveTo && f.effectiveTo < f.effectiveFrom) return '적용 종료일은 시작일보다 앞일 수 없어요';
  if ((f.memo ?? '').trim().length > 200) return '메모는 200자까지 쓸 수 있어요';
  return null;
}

const overlaps = (a: LeaveRateSave, b: LeaveRateSave) =>
  !(a.effectiveTo != null && a.effectiveTo < b.effectiveFrom) && !(b.effectiveTo != null && b.effectiveTo < a.effectiveFrom);

/** 데모·테스트용(빈 규칙, 가짜 휴직 유형). */
export function createMockLeaveRateApi(leaveTypes: LeaveType[] = [
  { code: 'SICK', name: '질병휴직', parental: false }, { code: 'PARENTAL', name: '육아휴직', parental: true },
]): LeaveRateApi {
  let seq = 1;
  const rules: LeaveRate[] = [];
  const build = (r: LeaveRateSave, id: number): LeaveRate => {
    const o = rules.find((x) => x.ruleId !== id && x.leaveTypeCode === r.leaveTypeCode && x.itemCode === r.itemCode && overlaps(x, r));
    if (o) throw new ApiError(409, `같은 휴직 유형·항목에 기간이 겹치는 지급률이 있어요 (${o.effectiveFrom}부터)`);
    const name = leaveTypes.find((t) => t.code === r.leaveTypeCode)?.name ?? r.leaveTypeCode;
    return { ...r, ruleId: id, leaveTypeName: name, memo: r.memo?.trim() || null };
  };
  return {
    async list() { return structuredClone({ rules, leaveTypes }); },
    async create(req) {
      const row = build(req, seq);
      seq++;
      rules.push(row);
      return structuredClone(row);
    },
    async update(id, req) {
      const i = rules.findIndex((x) => x.ruleId === id);
      if (i < 0) throw new ApiError(404, '휴직 지급률을 찾을 수 없어요');
      rules[i] = build(req, id);
      return structuredClone(rules[i]);
    },
    async remove(id) {
      const i = rules.findIndex((x) => x.ruleId === id);
      if (i < 0) throw new ApiError(404, '휴직 지급률을 찾을 수 없어요');
      rules.splice(i, 1);
    },
  };
}

export const leaveRateApi: LeaveRateApi = import.meta.env.VITE_API === 'mock' ? createMockLeaveRateApi() : httpLeaveRateApi;
