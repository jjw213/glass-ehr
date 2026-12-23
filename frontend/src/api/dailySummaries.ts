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
import { download, upload, type DownloadedFile, type ImportApi, type ImportConfirmed, type ImportPreview } from './employeeImport';

export interface DeptOption { deptId: number; name: string; parentId: number | null }
/** 담당자가 고칠 수 있는 집계 항목(#315, 서버 WorkSummaryOverrideItem). */
export type OverrideItem = 'WORKED' | 'REGULAR' | 'EXTRA' | 'OVERTIME' | 'NIGHT' | 'HOLIDAY' | 'HOLIDAY_EXCESS';
export const OVERRIDE_ITEM_TEXT: Record<OverrideItem, string> = {
  WORKED: '실근로', REGULAR: '소정', EXTRA: '법내 초과', OVERTIME: '연장', NIGHT: '야간', HOLIDAY: '휴일', HOLIDAY_EXCESS: '휴일 초과',
};
/**
 * 한 칸(#315). valueMinutes 가 null 이면 수정 없음(계산값 그대로). calcChanged = 수정한 뒤 다시 계산해 계산값이 수정 당시와 달라짐.
 * source: MANUAL 수기 | EXCEL 엑셀.
 */
export interface SummaryCell {
  item: OverrideItem; calcMinutes: number; valueMinutes: number | null; reason: string | null; source: string | null;
  by: string | null; at: string | null; calcChanged: boolean;
}
/** 시간 값은 유효 값(수정 값이 있으면 그 값). items·overridden·calcChanged 는 #315(데모 데이터에는 없을 수 있다). */
export interface SummaryDay {
  date: string; dayKind: string; contractMinutes: number | null; workedMinutes: number | null; overtimeMinutes: number | null;
  nightMinutes: number | null; holidayMinutes: number | null; leaveKind: string | null; issues: string | null; calculatedAt: string | null;
  items?: SummaryCell[]; overridden?: boolean; calcChanged?: boolean;
}
export interface OverrideRequest { empId: number; date: string; item: OverrideItem; minutes: number; reason: string }
export interface OverrideCancelRequest { empId: number; date: string; item: OverrideItem; reason: string }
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
  /** #315 수기 수정·수정 취소(사유 필수). 마감된 근태 월은 서버가 409 로 막는다. EMP_WRITE. */
  setOverride(req: OverrideRequest): Promise<SummaryCell>;
  cancelOverride(req: OverrideCancelRequest): Promise<SummaryCell>;
  /** #315 엑셀(CSV) 가져오기: 양식 → 미리보기(행별 오류) → 확정. 수정 기록은 묶음 되돌리기 대신 칸마다 수정 취소를 쓴다. */
  overrideImport: ImportApi;
}

/** 근무 집계 수정 가져오기는 묶음 되돌리기가 없다(칸마다 수정 취소). */
const noBatches: Pick<ImportApi, 'batches' | 'undo'> = {
  batches: async () => [],
  undo: async () => { throw new Error('근무 집계 수정은 칸마다 수정 취소를 써 주세요'); },
};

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
  setOverride: (req) => call<SummaryCell>('POST', '/attendance/daily-summaries/overrides', req),
  cancelOverride: (req) => call<SummaryCell>('POST', '/attendance/daily-summaries/overrides/cancel', req),
  overrideImport: {
    template: () => download('/imports/work-summary-overrides/template', 'work-summary-override-template.csv'),
    preview: (file) => upload<ImportPreview>('/imports/work-summary-overrides/preview', file),
    confirm: (file) => upload<ImportConfirmed>('/imports/work-summary-overrides/confirm', file),
    ...noBatches,
  },
};

/** 화면 표의 칸 → 수정 항목. 휴일 칸은 8시간 이내·초과 합계라 둘 다 본다. */
const CELL_ITEMS: Record<'worked' | 'overtime' | 'night' | 'holiday', OverrideItem[]> = {
  worked: ['WORKED'], overtime: ['OVERTIME'], night: ['NIGHT'], holiday: ['HOLIDAY', 'HOLIDAY_EXCESS'],
};
export type BoardCell = keyof typeof CELL_ITEMS;
/** 표의 한 칸에 걸린 수정 칸들(수정 값이 있는 것만). */
export function overriddenCells(day: SummaryDay, cell: BoardCell): SummaryCell[] {
  return (day.items ?? []).filter((c) => c.valueMinutes !== null && CELL_ITEMS[cell].includes(c.item));
}

/**
 * 데모·테스트용 수정 기록(메모리). 보드 결과의 날짜마다 실근로·연장·야간·휴일 칸을 만들고 수정 값을 입힌다.
 * lockedMonths 의 날은 서버처럼 거부한다.
 */
function memoryOverrides(locked: (month: string) => boolean | Promise<boolean>) {
  const saved = new Map<string, SummaryCell>();
  const key = (empId: number, date: string, item: OverrideItem) => `${empId}|${date}|${item}`;
  const calcOf = (d: SummaryDay, item: OverrideItem) =>
    ({ WORKED: d.workedMinutes, OVERTIME: d.overtimeMinutes, NIGHT: d.nightMinutes, HOLIDAY: d.holidayMinutes } as Partial<Record<OverrideItem, number | null>>)[item] ?? 0;
  const decorate = (empId: number, d: SummaryDay): SummaryDay => {
    const items = (['WORKED', 'OVERTIME', 'NIGHT', 'HOLIDAY'] as OverrideItem[]).map((item) => {
      const s = saved.get(key(empId, d.date, item));
      const calc = calcOf(d, item);
      return s ? { ...s, calcMinutes: calc, calcChanged: s.calcMinutes !== calc } : { item, calcMinutes: calc, valueMinutes: null, reason: null, source: null, by: null, at: null, calcChanged: false };
    });
    const eff = (item: OverrideItem) => items.find((c) => c.item === item)!;
    const v = (item: OverrideItem) => eff(item).valueMinutes ?? eff(item).calcMinutes;
    return { ...d, items, workedMinutes: v('WORKED'), overtimeMinutes: v('OVERTIME'), nightMinutes: v('NIGHT'), holidayMinutes: v('HOLIDAY'),
      overridden: items.some((c) => c.valueMinutes !== null), calcChanged: items.some((c) => c.calcChanged) };
  };
  const guard = async (date: string) => {
    if (await locked(date.slice(0, 7))) throw new Error(`${date.slice(0, 7)} 근태 월이 마감되어 고칠 수 없어요. 마감 후 수정 요청을 내 주세요`);
  };
  return {
    apply(emps: EmpBoard[]): EmpBoard[] {
      return emps.map((e) => {
        const days = e.days.map((d) => decorate(e.empId, d));
        const sum = (f: (d: SummaryDay) => number | null) => days.reduce((n, d) => n + (f(d) ?? 0), 0);
        return { ...e, days, totals: { ...e.totals, workedMinutes: sum((d) => d.workedMinutes), overtimeMinutes: sum((d) => d.overtimeMinutes),
          nightMinutes: sum((d) => d.nightMinutes), holidayMinutes: sum((d) => d.holidayMinutes) } };
      });
    },
    async set(req: OverrideRequest, emps: EmpBoard[]): Promise<SummaryCell> {
      await guard(req.date);
      if (!req.reason.trim()) throw new Error('사유를 써 주세요');
      const day = emps.find((e) => e.empId === req.empId)?.days.find((d) => d.date === req.date);
      if (!day) throw new Error('그날 근무 집계가 없어요. 먼저 다시 계산해 주세요');
      const calc = calcOf(day, req.item);
      const c: SummaryCell = { item: req.item, calcMinutes: calc, valueMinutes: req.minutes, reason: req.reason.trim(), source: 'MANUAL', by: 'demo', at: new Date().toISOString(), calcChanged: false };
      saved.set(key(req.empId, req.date, req.item), c);
      return c;
    },
    async cancel(req: OverrideCancelRequest): Promise<SummaryCell> {
      await guard(req.date);
      if (!req.reason.trim()) throw new Error('사유를 써 주세요');
      const k = key(req.empId, req.date, req.item);
      const s = saved.get(k);
      if (!s) throw new Error('이 칸에는 되돌릴 수정 값이 없어요');
      saved.delete(k);
      return { ...s, valueMinutes: null, reason: null, source: null, by: null, at: null };
    },
  };
}

/** 데모·테스트용 가져오기: 미리보기는 형식만 보고, 확정은 행 수만 돌려준다. */
function memoryImport(): ImportApi {
  return {
    template: async () => ({ blob: new Blob(['﻿사번*,근무일*,항목*,값(분)*,사유*\r\n'], { type: 'text/csv' }), filename: 'work-summary-override-template.csv' }),
    preview: async () => ({ totalRows: 0, errorRows: 0, confirmable: false, fileErrors: ['데모에서는 파일을 검사하지 않아요'], shownColumns: [], rows: [] }),
    confirm: async () => ({ batchId: 0, created: 0, labels: [] }),
    ...noBatches,
  };
}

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
  const overrides = memoryOverrides((month) => locked.includes(month));
  return {
    async board(q) {
      const needle = q.q.trim().toLowerCase();
      return {
        from: q.from, to: q.to, depts, lockedMonths: monthsBetween(q.from, q.to).filter((m) => locked.includes(m)),
        employees: overrides.apply(emps.filter((e) => !needle || e.empNo.toLowerCase().includes(needle) || e.name.toLowerCase().includes(needle))),
      };
    },
    setOverride: (req) => overrides.set(req, emps),
    cancelOverride: (req) => overrides.cancel(req),
    overrideImport: memoryImport(),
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
  const overrides = memoryOverrides(async (month) => (await lockedMonths(`${month}-01`, `${month}-01`).catch((): string[] => [])).includes(month));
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
    return { from: q.from, to: q.to, depts: demoSummaryDepartments, employees: overrides.apply(employees), lockedMonths: await lockedMonths(q.from, q.to) };
  }
  return {
    board,
    setOverride: async (req) => overrides.set(req, demoWorkSummaries(req.date, req.date, today)),
    cancelOverride: (req) => overrides.cancel(req),
    overrideImport: memoryImport(),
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
