/**
 * 근무 집계 화면 API (#314). 백엔드: WorkHoursController·DailySummaryBoardService (Spring). 응답 형식은 서버 레코드와 같다.
 * - GET `/attendance/daily-summaries/board`: 기간·부서(하위 포함)·사번/이름 검색. 기간에 재직한 사원별 날짜 목록과 합계,
 *   기간 안 마감된 근태 월(lockedMonths). 조회 EMP_READ_ALL.
 * - GET `/board/export`: 같은 범위 CSV(UTF-8 BOM, 엑셀에서 열림). 서버가 대상 사원마다 다운로드 로그를 남긴다.
 * - POST `/recalculate-bulk`: 법인 재직 사원 전체(ALL) / 고른 사원(SELECTED) 일괄 재계산. EMP_WRITE.
 *   서버가 사원마다 따로 계산·저장하고, 마감된 달은 건너뛴 뒤 skippedMonths 로 알려 준다.
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 법령 수치 없음 — 이미 있는 집계 계산을 다시 부를 뿐이다.
 */
import { call } from './http';
import { seoulToday } from './employees';
import { attendanceCloseApi, ATTENDANCE_MONTH } from './attendanceClose';
import { demoSummaryDepartments, demoWorkSummaries } from '../data/demoWorkSummaries';
import { download, type DownloadedFile } from './employeeImport';

export interface DeptOption { deptId: number; name: string; parentId: number | null }
export interface SummaryDay {
  date: string; dayKind: string; contractMinutes: number | null; workedMinutes: number | null; overtimeMinutes: number | null;
  nightMinutes: number | null; holidayMinutes: number | null; leaveKind: string | null; issues: string | null; calculatedAt: string | null;
}
export interface SummaryTotals { contractMinutes: number; workedMinutes: number; overtimeMinutes: number; nightMinutes: number; holidayMinutes: number; days: number }
export interface EmpBoard { empId: number; empNo: string; name: string; deptName: string | null; days: SummaryDay[]; totals: SummaryTotals }
export interface Board { from: string; to: string; depts: DeptOption[]; lockedMonths: string[]; employees: EmpBoard[] }
export interface BoardQuery { from: string; to: string; deptId: number | null; includeSub: boolean; q: string }
export interface EmpRef { empId: number; empNo: string; name: string; reason: string }
export interface BulkResult { targets: number; processed: number; failed: number; skipped: number; failures: EmpRef[]; skips: EmpRef[]; skippedMonths: string[] }
export type BulkTarget = 'ALL' | 'SELECTED';
export interface BulkRequest { target: BulkTarget; empIds: number[]; from: string; to: string }

export interface DailySummaryApi {
  board(q: BoardQuery): Promise<Board>;
  exportBoard(q: BoardQuery): Promise<DownloadedFile>;
  recalculateBulk(req: BulkRequest): Promise<BulkResult>;
}

function query(q: BoardQuery) {
  const p = new URLSearchParams({ from: q.from, to: q.to, includeSub: String(q.includeSub) });
  if (q.deptId !== null) p.set('deptId', String(q.deptId));
  if (q.q.trim()) p.set('q', q.q.trim());
  return p.toString();
}

export const httpDailySummaryApi: DailySummaryApi = {
  board: (q) => call<Board>('GET', `/attendance/daily-summaries/board?${query(q)}`),
  exportBoard: (q) => download(`/attendance/daily-summaries/board/export?${query(q)}`, `work-summary-${q.from}_${q.to}.csv`),
  recalculateBulk: (req) => call<BulkResult>('POST', '/attendance/daily-summaries/recalculate-bulk', req),
};

export const DAY_KIND_TEXT: Record<string, string> = { WORKDAY: '근무일', OFFDAY: '휴무일', HOLIDAY: '휴일' };

/** 'YYYY-MM' 의 첫날·마지막 날 */
export function monthRange(month: string): { from: string; to: string } {
  const [y, m] = month.split('-').map(Number);
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return { from: `${month}-01`, to: `${month}-${String(last).padStart(2, '0')}` };
}

/** [from, to] 에 걸친 'YYYY-MM' 목록 */
export function monthsBetween(from: string, to: string): string[] {
  const out: string[] = [];
  let [y, m] = from.slice(0, 7).split('-').map(Number);
  const end = to.slice(0, 7);
  for (let i = 0; i < 1200; i++) {
    const cur = `${y}-${String(m).padStart(2, '0')}`;
    if (cur > end) break;
    out.push(cur);
    m += 1; if (m > 12) { m = 1; y += 1; }
  }
  return out;
}

/** 데모·테스트용. 사람·부서는 가짜 값. lockedMonths 의 달은 다시 계산하지 않는다. */
export function createMockDailySummaryApi(opts: { lockedMonths?: string[]; employees?: EmpBoard[] } = {}): DailySummaryApi {
  const locked = opts.lockedMonths ?? [];
  const depts: DeptOption[] = [
    { deptId: 10, name: '가짜개발본부', parentId: null }, { deptId: 11, name: '가짜개발1팀', parentId: 10 }, { deptId: 12, name: '가짜영업팀', parentId: null },
  ];
  const emps: EmpBoard[] = opts.employees ?? [
    { empId: 1, empNo: 'E0001', name: '가짜사원A', deptName: '가짜개발본부', days: [], totals: { contractMinutes: 0, workedMinutes: 0, overtimeMinutes: 0, nightMinutes: 0, holidayMinutes: 0, days: 0 } },
    { empId: 2, empNo: 'E0002', name: '가짜사원B', deptName: '가짜개발1팀', days: [], totals: { contractMinutes: 0, workedMinutes: 0, overtimeMinutes: 0, nightMinutes: 0, holidayMinutes: 0, days: 0 } },
  ];
  return {
    async board(q) {
      const needle = q.q.trim().toLowerCase();
      return {
        from: q.from, to: q.to, depts, lockedMonths: monthsBetween(q.from, q.to).filter((m) => locked.includes(m)),
        employees: emps.filter((e) => !needle || e.empNo.toLowerCase().includes(needle) || e.name.toLowerCase().includes(needle)),
      };
    },
    async exportBoard(q) {
      return { blob: new Blob(['﻿사번,성명\r\n'], { type: 'text/csv' }), filename: `work-summary-${q.from}_${q.to}.csv` };
    },
    async recalculateBulk(req) {
      const skippedMonths = monthsBetween(req.from, req.to).filter((m) => locked.includes(m));
      const allLocked = skippedMonths.length === monthsBetween(req.from, req.to).length;
      const targets = req.target === 'ALL' ? emps : emps.filter((e) => req.empIds.includes(e.empId));
      return {
        targets: targets.length, processed: allLocked ? 0 : targets.length, failed: 0, skipped: allLocked ? targets.length : 0,
        failures: [], skips: allLocked ? targets.map((e) => ({ empId: e.empId, empNo: e.empNo, name: e.name, reason: '마감된 달이에요' })) : [], skippedMonths,
      };
    },
  };
}

export function createDemoDailySummaryApi(today = seoulToday()): DailySummaryApi {
  async function lockedMonths(from: string, to: string) {
    const periods = await Promise.all(monthsBetween(from, to).map((month) => attendanceCloseApi.period(ATTENDANCE_MONTH, month)));
    return periods.filter((period) => period.locked).map((period) => period.month);
  }
  async function board(q: BoardQuery): Promise<Board> {
    const deptIds = new Set([q.deptId]);
    if (q.includeSub) {
      for (const parentId of deptIds) {
        if (parentId !== null) demoSummaryDepartments.filter((dept) => dept.parentId === parentId).forEach((dept) => deptIds.add(dept.deptId));
      }
    }
    const needle = q.q.trim().toLowerCase();
    const employees = demoWorkSummaries(q.from, q.to, today).filter((emp) =>
      (q.deptId === null || deptIds.has(emp.deptId)) &&
      (emp.empNo.toLowerCase().includes(needle) || emp.name.toLowerCase().includes(needle)));
    return { from: q.from, to: q.to, depts: demoSummaryDepartments, employees, lockedMonths: await lockedMonths(q.from, q.to) };
  }
  return {
    board,
    async exportBoard(q) {
      const { employees } = await board(q);
      const rows = employees.flatMap((emp) => emp.days.map((day) =>
        [emp.empNo, emp.name, day.date, day.contractMinutes, day.workedMinutes, day.overtimeMinutes].join(',')));
      return { blob: new Blob(['﻿사번,성명,날짜,소정근로(분),실근로(분),연장근로(분)\r\n', rows.join('\r\n')], { type: 'text/csv;charset=utf-8' }),
        filename: `work-summary-${q.from}_${q.to}.csv` };
    },
    async recalculateBulk(req) {
      const result = await board({ from: req.from, to: req.to, deptId: null, includeSub: false, q: '' });
      return createMockDailySummaryApi({ employees: result.employees, lockedMonths: result.lockedMonths }).recalculateBulk(req);
    },
  };
}

export const dailySummaryApi: DailySummaryApi = import.meta.env.VITE_API === 'mock' ? createDemoDailySummaryApi() : httpDailySummaryApi;
