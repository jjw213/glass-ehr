/**
 * 중간 구독 기초 데이터 (#422, docs/payroll-design.md 7.1). 백엔드: PayOpeningController `/api/pay-opening`.
 * 준비 순서 안내는 단계별 개수만 받는다(금액 없음). 가져오기는 데이터 가져오기 공통 부품(importApiAt)을 쓴다.
 */
import { call } from './http';
import { importApiAt, type ImportApi } from './employeeImport';

/** startMonth: 급여 시작 귀속월(YYYY-MM, 없으면 null). 나머지는 행 수. */
export interface PayReadiness { gaps?: { from: string; to: string }[]; startMonth: string | null; payItems: number; empWithWage: number; openingMonths: number; openingWages: number }

export type OpeningKind = 'months' | 'wages';

export interface PayOpeningApi {
  readiness(): Promise<PayReadiness>;
  imports: Record<OpeningKind, ImportApi>;
}

export const payOpeningApi: PayOpeningApi = {
  readiness: () => call('GET', '/pay-opening/readiness'),
  imports: {
    months: importApiAt('/pay-opening/months/import', 'pay-opening-month-import-template.csv'),
    wages: importApiAt('/pay-opening/wages/import', 'pay-opening-wage-import-template.csv'),
  },
};

/** 준비 순서: 시작 귀속월 → 급여항목 → 사원 급여 정보 → 기초 데이터. 기초 데이터는 연도 중간에 시작한 경우에만 필요하다. */
export interface ReadyStep { title: string; done: boolean; note: string; optional?: boolean }

export function readySteps(r: PayReadiness): ReadyStep[] {
  return [
    { title: '시작 귀속월', done: r.startMonth !== null, note: r.startMonth ? `${r.startMonth}부터 급여를 계산해요` : '아래 차수 목록의 "시작 월 설정"에서 정해 주세요' },
    { title: '급여항목', done: r.payItems > 0, note: r.payItems > 0 ? `${r.payItems}개 등록` : '급여관리 > 급여항목에서 지급·공제 항목을 만들어 주세요' },
    { title: '사원 급여 정보', done: r.empWithWage > 0, note: r.empWithWage > 0 ? `${r.empWithWage}명 임금 등록` : '급여관리 > 사원 급여 정보에서 임금·세금·보험 기준을 넣어 주세요' },
    {
      title: '기초 데이터', done: r.openingMonths + r.openingWages > 0, optional: true,
      note: r.openingMonths + r.openingWages > 0 ? `올해 누계 ${r.openingMonths}건 · 최근 임금 ${r.openingWages}건`
        : '연도 중간에 시작했거나 끊겼다가 다시 시작했다면 우리 차수가 없는 달의 올해 누계·최근 임금을 가져와 주세요',
    },
  ];
}
