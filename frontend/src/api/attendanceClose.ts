/**
 * 근태 월 마감 화면 API (#301). 서버는 그대로 쓴다:
 * - 작업 흐름 `/api/work-periods/{kind}/{month}`·advance·revert (#219), 마감 일정 `/{kind}/schedule` (#220),
 *   마감 후 수정 요청 `/api/work-periods/corrections`·resolve
 * - 근태 마감 점검·이력·확정본 `/api/attendance/month-close/{month}`·`/confirmed` (#39)
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 법령 수치 없음 — 마감은 이미 계산된 집계를 확정할 뿐이다.
 */
import { call } from './http';
import { seoulToday } from './employees';
import { demoWorkSummaries } from '../data/demoWorkSummaries';
import { ApiError } from './types';
import { download, type DownloadedFile } from './employeeImport';
import type { PeriodKind, PeriodView } from './payrollInputs';

export const ATTENDANCE_MONTH: PeriodKind = 'ATTENDANCE_MONTH';

/** 단계 변경 이력(서버 HistRow). action 은 ADVANCE·REVERT 등. */
export interface HistRow {
  histId: number; action: string; fromStage: string | null; toStage: string; reason: string | null;
  actorLoginId: string | null; actorEmpId: number | null; actedAt: string;
}
export interface PeriodDetail extends PeriodView { history: HistRow[] }

/** 마감 점검 항목(서버 CheckItem). resolved=false 인 항목이 남으면 마감이 거부된다. */
export interface CheckItem { kind: string; refId: number | null; empId: number; empNo: string; empName: string; workDate: string; resolved: boolean }
export interface CloseRow { closeSeq: number; empCount: number; closedBy: string; closedEmpId: number | null; closedAt: string }
/** payrollExport = 급여 연계 자료 내려받기 허용(#427: 급여 구독이면 항상, 아니면 운영자 정책). 서버가 내려받을 때 다시 막는다. */
/** checklist.notice = 근태 종료 뒤 마지막 달 마감 안내(#430). 없으면 null·생략. */
export interface CloseView { checklist: { month: string; stage: string; items: CheckItem[]; blocking: boolean; notice?: string | null }; closes: CloseRow[]; payrollExport?: boolean }

/** 급여 연계 자료 시간 표시: 분 정수 / 시간 소수(서버 PayrollLinkExportService.Unit) */
export type PayrollExportUnit = 'MINUTE' | 'HOUR';
export const PAYROLL_EXPORT_UNIT_LABEL: Record<PayrollExportUnit, string> = { MINUTE: '분', HOUR: '시간(소수)' };

export interface ClosedEmp {
  empId: number; empNo: string; empName: string; scheduledDays: number; workedDays: number; leaveMinutes: number;
  recognizedMinutes: number; regularMinutes: number; extraMinutes: number; overtimeMinutes: number; nightMinutes: number;
  holidayMinutes: number; holidayExcessMinutes: number;
}
export interface Confirmed { month: string; closeSeq: number; closedAt: string; employees: ClosedEmp[] }

export type CorrectionStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN' | 'RESOLVED';
export interface CorrectionRow {
  correctionId: number; kind: string; month: string; requesterEmpId: number | null; requesterName: string | null;
  requesterLoginId: string | null; content: string; status: CorrectionStatus; requestedAt: string; decidedAt: string | null;
  resolution: 'REVERT' | 'RETRO' | null; resolveNote: string | null; resolvedBy: string | null; resolvedAt: string | null;
}

/** 마감 일정(서버 ScheduleView). reviewDay·closeDay 는 귀속월 다음 달의 날짜(1~28). month 를 주면 그 달 기한 날짜도 온다. */
export interface ScheduleView {
  kind: string; configured: boolean; reviewDay: number | null; closeDay: number | null; autoAdvance: boolean;
  updatedBy: string | null; updatedAt: string | null; month: string | null; reviewFrom: string | null; closeOn: string | null;
}
export interface ScheduleRequest { reviewDay: number; closeDay: number; autoAdvance: boolean }

/** 서버 WorkPeriodService.REASON_MAX, WorkPeriodScheduleService.DAY_MAX 와 같은 값 */
export const REASON_MAX = 500;
export const DAY_MAX = 28;

export const CHECK_KIND_LABEL: Record<string, string> = {
  CORRECTION: '결재 중 정정', LEAVE: '결재 중 휴가', EXCEPTION: '결재 중 근태 예외', MISSING_OUT: '퇴근 누락', MISSING_PUNCH_REVIEW: '미타각 확인 필요',
};
export const CORRECTION_STATUS_LABEL: Record<CorrectionStatus, string> = {
  PENDING: '결재 중', APPROVED: '승인(처리 대기)', REJECTED: '반려', WITHDRAWN: '회수', RESOLVED: '처리 완료',
};
export const RESOLUTION_LABEL: Record<string, string> = { REVERT: '되돌려 다시 마감', RETRO: '다음 달 소급' };

/** 분 → 'H시간 M분' */
export function minutesText(m: number) {
  const h = Math.floor(m / 60), r = m % 60;
  return h > 0 ? (r > 0 ? `${h}시간 ${r}분` : `${h}시간`) : `${r}분`;
}

/** 'YYYY-MM' 부터 거슬러 n개월(최근 달이 앞) */
export function recentMonths(from: string, n = 12): string[] {
  let [y, m] = from.split('-').map(Number);
  const out: string[] = [];
  for (let i = 0; i < n; i++) {
    out.push(`${y}-${String(m).padStart(2, '0')}`);
    m -= 1;
    if (m === 0) { m = 12; y -= 1; }
  }
  return out;
}

/** 일정 입력 검사(서버 WorkPeriodScheduleService 와 같은 기준: 1~28일, 검토 시작일 ≤ 마감일). */
export function validateSchedule(reviewDay: string, closeDay: string, autoAdvance: boolean): ScheduleRequest | string {
  const r = Number(reviewDay), c = Number(closeDay);
  if (!/^\d+$/.test(reviewDay.trim()) || r < 1 || r > DAY_MAX) return `검토 시작일은 1~${DAY_MAX}일 중에서 골라 주세요`;
  if (!/^\d+$/.test(closeDay.trim()) || c < 1 || c > DAY_MAX) return `마감일은 1~${DAY_MAX}일 중에서 골라 주세요`;
  if (r > c) return '검토 시작일은 마감일보다 늦을 수 없어요';
  return { reviewDay: r, closeDay: c, autoAdvance };
}

export interface AttendanceCloseApi {
  period(kind: PeriodKind, month: string): Promise<PeriodDetail>;
  advance(month: string, from: string): Promise<PeriodDetail>;
  revert(month: string, from: string, reason: string): Promise<PeriodDetail>;
  closeView(month: string): Promise<CloseView>;
  confirmed(month: string): Promise<Confirmed>;
  /** 급여 연계 자료 CSV(#427). 마감된 달만(아니면 409), 허용되지 않으면 403. 서버가 내려받기 기록을 남긴다. */
  payrollExport(month: string, unit: PayrollExportUnit, externalNo: boolean): Promise<DownloadedFile>;
  corrections(status?: CorrectionStatus): Promise<CorrectionRow[]>;
  resolve(id: number, resolution: 'REVERT' | 'RETRO', note: string): Promise<CorrectionRow>;
  schedule(month?: string): Promise<ScheduleView>;
  saveSchedule(req: ScheduleRequest): Promise<ScheduleView>;
  deleteSchedule(): Promise<ScheduleView>;
}

export const httpAttendanceCloseApi: AttendanceCloseApi = {
  period: (kind, month) => call('GET', `/work-periods/${kind}/${month}`),
  advance: (month, from) => call('POST', `/work-periods/${ATTENDANCE_MONTH}/${month}/advance`, { from, reason: null }),
  revert: (month, from, reason) => call('POST', `/work-periods/${ATTENDANCE_MONTH}/${month}/revert`, { from, reason }),
  closeView: (month) => call('GET', `/attendance/month-close/${month}`),
  confirmed: (month) => call('GET', `/attendance/month-close/${month}/confirmed`),
  payrollExport: (month, unit, externalNo) => download(`/attendance/month-close/${month}/payroll-export?unit=${unit}&externalNo=${externalNo}`, `payroll-link-${month}.csv`),
  corrections: (status) => call('GET', `/work-periods/corrections${status ? `?status=${status}` : ''}`),
  resolve: (id, resolution, note) => call('POST', `/work-periods/corrections/${id}/resolve`, { resolution, note }),
  schedule: (month) => call('GET', `/work-periods/${ATTENDANCE_MONTH}/schedule${month ? `?month=${month}` : ''}`),
  saveSchedule: (req) => call('PUT', `/work-periods/${ATTENDANCE_MONTH}/schedule`, req),
  deleteSchedule: () => call('DELETE', `/work-periods/${ATTENDANCE_MONTH}/schedule`),
};

/**
 * 데모·테스트용. 사람은 모두 가짜(2099년). stage 는 근태 월 단계, payrollStage 는 같은 월 급여 단계,
 * blockers 는 마감 때 남아 있는 점검 항목(있으면 마감 거부 409). payrollExport=false 면 급여 연계 자료가 막힌 회사(403).
 */
export function createMockAttendanceCloseApi(opts: { stage?: string; payrollStage?: string; blockers?: CheckItem[]; demoToday?: string; payrollExport?: boolean } = {}): AttendanceCloseApi {
  const stages = ['OPEN', 'REVIEW', 'CLOSED'];
  const payrollStages = ['INPUT', 'CALCULATED', 'CONFIRMED', 'PAID'];
  const state = new Map<string, string>();
  const isDemoMonth = (m: string) => !!opts.demoToday && m.slice(0, 4) === opts.demoToday.slice(0, 4);
  const stageOf = (m: string) => state.get(m) ?? (m === '2099-03' ? opts.stage ?? 'OPEN' : isDemoMonth(m) ? 'OPEN' : 'CLOSED');
  const payroll = opts.payrollStage ?? 'INPUT';
  const history: HistRow[] = [{ histId: 1, action: 'ADVANCE', fromStage: 'OPEN', toStage: 'REVIEW', reason: null, actorLoginId: 'demo-hr', actorEmpId: 1, actedAt: '2099-04-02T09:00:00' }];
  const items: CheckItem[] = structuredClone(opts.blockers ?? []);
  const closes = new Map<string, CloseRow[]>();
  const histories = new Map<string, HistRow[]>([['2099-03', history]]);
  const appendHistory = (month: string, row: Omit<HistRow, 'histId'>) => {
    const rows = histories.get(month) ?? [];
    histories.set(month, [...rows, { ...row, histId: rows.length + 1 }]);
  };
  const actedAt = (fallback: string) => opts.demoToday ? `${opts.demoToday}T09:00:00` : fallback;
  let schedule: ScheduleView = { kind: ATTENDANCE_MONTH, configured: false, reviewDay: null, closeDay: null, autoAdvance: true, updatedBy: null, updatedAt: null, month: null, reviewFrom: null, closeOn: null };
  const corrections: CorrectionRow[] = [
    { correctionId: 11, kind: ATTENDANCE_MONTH, month: '2099-02', requesterEmpId: 2, requesterName: '가짜사원B', requesterLoginId: 'fake-b', content: '2월 10일 연장근로 누락', status: 'APPROVED', requestedAt: '2099-03-05T10:00:00', decidedAt: '2099-03-06T10:00:00', resolution: null, resolveNote: null, resolvedBy: null, resolvedAt: null },
    { correctionId: 12, kind: 'PAYROLL_MONTH', month: '2099-02', requesterEmpId: 2, requesterName: '가짜사원B', requesterLoginId: 'fake-b', content: '급여 건', status: 'APPROVED', requestedAt: '2099-03-05T10:00:00', decidedAt: null, resolution: null, resolveNote: null, resolvedBy: null, resolvedAt: null },
  ];
  const view = (kind: PeriodKind, month: string): PeriodDetail => kind === 'PAYROLL_MONTH'
    ? { kind, kindLabel: '급여 월', month, stage: payroll, stages: payrollStages, locked: payrollStages.indexOf(payroll) >= 2, history: [] }
    : { kind, kindLabel: '근태 월', month, stage: stageOf(month), stages, locked: stageOf(month) === 'CLOSED', history: structuredClone(histories.get(month) ?? []) };
  const set = (m: string, s: string) => { state.set(m, s); };
  const emp = (empId: number, empNo: string, empName: string, overtime: number): ClosedEmp => ({
    empId, empNo, empName, scheduledDays: 20, workedDays: 20, leaveMinutes: 0, recognizedMinutes: 9600 + overtime, regularMinutes: 9600,
    extraMinutes: overtime, overtimeMinutes: overtime, nightMinutes: 60, holidayMinutes: 0, holidayExcessMinutes: 0,
  });
  const employeesFor = (month: string): ClosedEmp[] => {
    if (!opts.demoToday || !isDemoMonth(month)) return [emp(1, 'E0001', '가짜사원A', 180), emp(2, 'E0002', '가짜사원B', 90)];
    return demoWorkSummaries(`${month}-01`, `${month}-31`, opts.demoToday).map(({ empId, empNo, name, days, totals }) => ({
      empId, empNo, empName: name, scheduledDays: days.filter((day) => (day.contractMinutes ?? 0) > 0).length,
      workedDays: days.filter((day) => (day.workedMinutes ?? 0) > 0).length, leaveMinutes: 0, recognizedMinutes: totals.workedMinutes,
      regularMinutes: totals.workedMinutes - totals.overtimeMinutes, extraMinutes: 0, overtimeMinutes: totals.overtimeMinutes,
      nightMinutes: 0, holidayMinutes: 0, holidayExcessMinutes: 0,
    }));
  };
  return {
    async period(kind, month) { return view(kind, month); },
    async advance(month, from) {
      const cur = stageOf(month);
      if (cur !== from) throw new ApiError(409, `근태 월 단계가 바뀌었어요(현재 ${cur})`);
      const i = stages.indexOf(cur);
      if (i === stages.length - 1) throw new ApiError(409, '근태 월은 이미 마지막 단계(CLOSED)예요');
      const open = items.filter((x) => !x.resolved);
      if (stages[i + 1] === 'CLOSED' && open.length > 0) {
        throw new ApiError(409, `마감 전 처리할 항목이 ${open.length}건 있어요: ${open.map((x) => `${x.empNo} ${x.empName} ${x.workDate} ${CHECK_KIND_LABEL[x.kind] ?? x.kind}`).join(', ')}`);
      }
      set(month, stages[i + 1]);
      appendHistory(month, { action: 'ADVANCE', fromStage: cur, toStage: stages[i + 1], reason: null, actorLoginId: 'demo-hr', actorEmpId: 1, actedAt: actedAt('2099-04-05T09:00:00') });
      if (stages[i + 1] === 'CLOSED') {
        const rows = closes.get(month) ?? [];
        closes.set(month, [...rows, { closeSeq: rows.length + 1, empCount: employeesFor(month).length, closedBy: 'demo-hr',
          closedEmpId: 1, closedAt: actedAt('2099-04-05T09:00:00') }]);
      }
      return view(ATTENDANCE_MONTH, month);
    },
    async revert(month, from, reason) {
      const cur = stageOf(month);
      if (cur !== from) throw new ApiError(409, `근태 월 단계가 바뀌었어요(현재 ${cur})`);
      if (cur === 'CLOSED' && payroll !== 'INPUT') throw new ApiError(409, `${month} 급여 월이 ${payroll} 단계라 근태 마감을 되돌릴 수 없어요`);
      if (!reason.trim()) throw new ApiError(400, '되돌리는 사유를 적어 주세요');
      const prev = stages[stages.indexOf(cur) - 1];
      set(month, prev);
      appendHistory(month, { action: 'REVERT', fromStage: cur, toStage: prev, reason, actorLoginId: 'demo-admin', actorEmpId: 1, actedAt: actedAt('2099-04-06T09:00:00') });
      return view(ATTENDANCE_MONTH, month);
    },
    async closeView(month) {
      return { checklist: { month, stage: stageOf(month), items: structuredClone(items), blocking: items.some((x) => !x.resolved) }, closes: structuredClone(closes.get(month) ?? []), payrollExport: opts.payrollExport ?? true };
    },
    async payrollExport(month, unit, externalNo) {
      if (opts.payrollExport === false) throw new ApiError(403, '급여 연계 자료 내보내기가 허용되지 않은 회사예요');
      if (stageOf(month) !== 'CLOSED') throw new ApiError(409, `${month} 근태 월이 마감(CLOSED)되지 않아 확정 데이터가 없어요`);
      const t = (m: number) => (unit === 'HOUR' ? (m / 60).toFixed(2) : String(m)); // 데모 표시용
      const lines = [`${externalNo ? '외부 사번' : '사번'},성명,귀속월,근로일수,연장근로시간(${unit === 'HOUR' ? '시간' : '분'})`,
        ...employeesFor(month).map((e) => `${e.empNo},${e.empName},${month},${e.workedDays},${t(e.overtimeMinutes)}`)];
      return { blob: new Blob(['﻿' + lines.join('\r\n') + '\r\n'], { type: 'text/csv' }), filename: `payroll-link-${month}.csv` };
    },
    async confirmed(month) {
      if (stageOf(month) !== 'CLOSED') throw new ApiError(409, '마감된 달만 확정본이 있어요');
      const latest = closes.get(month)?.at(-1);
      return { month, closeSeq: latest?.closeSeq ?? 1, closedAt: latest?.closedAt ?? '2099-04-05T09:00:00', employees: employeesFor(month) };
    },
    async corrections(status) { return structuredClone(corrections.filter((c) => !status || c.status === status)); },
    async resolve(id, resolution, note) {
      const c = corrections.find((x) => x.correctionId === id);
      if (!c) throw new ApiError(404, '수정 요청을 찾을 수 없어요');
      if (c.status !== 'APPROVED') throw new ApiError(409, '승인된 수정 요청만 처리할 수 있어요');
      Object.assign(c, { status: 'RESOLVED', resolution, resolveNote: note || null, resolvedBy: 'demo-hr', resolvedAt: '2099-04-07T09:00:00' });
      return structuredClone(c);
    },
    async schedule(month) { return { ...schedule, month: month ?? null }; },
    async saveSchedule(req) {
      schedule = { ...schedule, configured: true, ...req, updatedBy: 'demo-hr', updatedAt: '2099-04-01T09:00:00' };
      return { ...schedule };
    },
    async deleteSchedule() {
      schedule = { ...schedule, configured: false, reviewDay: null, closeDay: null, autoAdvance: true };
      return { ...schedule };
    },
  };
}

export const attendanceCloseApi: AttendanceCloseApi = import.meta.env.VITE_API === 'mock' ? createMockAttendanceCloseApi({ demoToday: seoulToday() }) : httpAttendanceCloseApi;
