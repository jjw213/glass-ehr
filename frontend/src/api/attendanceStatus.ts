/**
 * 근태 현황 API (#40). 백엔드: backend/ AttendanceStatusController (Spring). 응답 형식은 AttendanceStatusService 레코드와 같다.
 *
 * - /me: 로그인 사원 본인의 월간 캘린더(저장된 일별 집계·출퇴근 기록·휴가).
 * - /team/*: 전체 조회 권한(인사)은 모든 부서, 부서장은 맡은 부서·하위부서만. 403 이면 화면이 팀 탭을 숨긴다.
 *   법정휴가 종류명은 서버가 '휴가'로 가려서 준다(#36).
 * - 내려받기: 서버가 대상 사원마다 개인정보 다운로드 로그를 남긴 뒤 CSV(UTF-8 BOM)를 준다.
 */
import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';

export interface LeaveMark { typeName: string; unit: string; status: string }

export interface CalendarDay {
  date: string;
  dayKind: string | null;
  firstIn: string | null;
  lastOut: string | null;
  calculated: boolean;
  workedMinutes: number | null;
  overtimeMinutes: number | null;
  nightMinutes: number | null;
  holidayMinutes: number | null;
  leaveMinutes: number | null;
  issues: string | null;
  leaves: LeaveMark[];
  /** 저장된 집계가 없는 간주 날을 저장하지 않고 계산한 미확정(계산 전) 값(#333). */
  provisional?: boolean;
}

/** provisional = 미확정(계산 전) 값이 섞였는지(#333). */
export interface Totals { workedMinutes: number; overtimeMinutes: number; nightMinutes: number; holidayMinutes: number; leaveDays: number; provisional?: boolean }

export interface MyMonth { month: string; empId: number; empName: string; days: CalendarDay[]; totals: Totals }

export interface DeptOption { deptId: number; name: string }

export type TodayStatus = 'WORKING' | 'DONE' | 'LEAVE' | 'NOT_IN' | 'OFF';

export interface EmpToday { empId: number; empNo: string; name: string; status: TodayStatus; firstIn: string | null; lastOut: string | null; leaveName: string | null;
  /** 그날 승인된 근태 구분(출장·외근 등, #374) 표시 이름. 여럿이면 ·로 잇는다. */
  typeName?: string | null }

export interface TeamToday { date: string; deptId: number | null; deptName: string | null; depts: DeptOption[]; counts: Record<TodayStatus, number>; employees: EmpToday[] }

export interface TeamDay {
  date: string;
  dayKind: string | null;
  workedMinutes: number | null;
  overtimeMinutes: number | null;
  leaveName: string | null;
  leavePending: boolean;
  firstIn: string | null;
  lastOut: string | null;
  missingOut: boolean;
  /** 저장된 집계가 없는 간주 날의 미확정(계산 전) 값(#333). */
  provisional?: boolean;
  /** 그날 승인된 근태 구분(출장·외근 등, #374) 표시 이름. */
  typeName?: string | null;
}

export interface EmpMonth { empId: number; empNo: string; name: string; days: TeamDay[]; totals: Totals }

export interface TeamMonth { month: string; deptId: number | null; deptName: string | null; depts: DeptOption[]; employees: EmpMonth[] }

export interface AttendanceStatusApi {
  mine(month: string): Promise<MyMonth>;
  teamToday(deptId: number | null): Promise<TeamToday>;
  teamMonth(deptId: number | null, month: string): Promise<TeamMonth>;
  exportTeamMonth(deptId: number | null, month: string): Promise<DownloadedFile>;
}

const deptQuery = (deptId: number | null) => (deptId == null ? '' : `deptId=${deptId}&`);

export const httpAttendanceStatusApi: AttendanceStatusApi = {
  mine: (month) => call('GET', `/attendance/status/me?month=${month}`),
  teamToday: (deptId) => call('GET', `/attendance/status/team/today${deptId == null ? '' : `?deptId=${deptId}`}`),
  teamMonth: (deptId, month) => call('GET', `/attendance/status/team/month?${deptQuery(deptId)}month=${month}`),
  exportTeamMonth: (deptId, month) =>
    download(`/attendance/status/team/month/export?${deptQuery(deptId)}month=${month}`, `attendance-${month}.csv`),
};

// ---- 표시 ----

export const TODAY_LABEL: Record<TodayStatus, string> = { WORKING: '근무 중', DONE: '퇴근', LEAVE: '휴가', NOT_IN: '미출근', OFF: '휴무' };

export const DAY_KIND_LABEL: Record<string, string> = { WORKDAY: '근무일', OFFDAY: '휴무일', HOLIDAY: '휴일' };

/** "2099-03-02T08:55:00" → "08:55" */
export const timeOf = (iso: string | null) => (iso ? iso.slice(11, 16) : '');

/** 분 → "8:30"(시:분). null 이면 빈 문자열. */
export function hm(min: number | null): string {
  if (min == null) return '';
  const h = Math.floor(min / 60);
  const m = min % 60;
  return `${h}:${String(m).padStart(2, '0')}`;
}

/** "YYYY-MM" 에서 n달 이동 */
export function shiftMonth(month: string, n: number): string {
  const [y, m] = month.split('-').map(Number);
  const d = new Date(Date.UTC(y, m - 1 + n, 1));
  return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}`;
}

/** 그달 1일의 요일(0=일) — 캘린더 앞쪽 빈칸 수 */
export const firstWeekday = (month: string) => new Date(`${month}-01T00:00:00Z`).getUTCDay();

// ---- 데모용 가짜 백엔드 ----

/** 브라우저 안의 가짜 백엔드(VITE_API=mock). 화면 확인용 고정 응답이며 사람·시각은 모두 가짜 값이다. */
export function createMockAttendanceStatusApi(): AttendanceStatusApi {
  const month = '2099-03';
  const days = (fill: (date: string, i: number) => Partial<CalendarDay>): CalendarDay[] =>
    Array.from({ length: 31 }, (_, i) => {
      const date = `${month}-${String(i + 1).padStart(2, '0')}`;
      const dow = new Date(`${date}T00:00:00Z`).getUTCDay();
      return {
        date, dayKind: dow === 0 ? 'HOLIDAY' : dow === 6 ? 'OFFDAY' : 'WORKDAY', firstIn: null, lastOut: null, calculated: false,
        workedMinutes: null, overtimeMinutes: null, nightMinutes: null, holidayMinutes: null, leaveMinutes: null, issues: null, leaves: [],
        ...fill(date, i),
      };
    });
  const mine: MyMonth = {
    month, empId: 1, empName: '데모사원',
    days: days((date, i) => (i === 1 ? { firstIn: `${date}T08:55:00`, lastOut: `${date}T19:05:00`, calculated: true, workedMinutes: 540, overtimeMinutes: 60, nightMinutes: 0, holidayMinutes: 0, leaveMinutes: 0 }
      : i === 2 ? { leaves: [{ typeName: '연차', unit: 'DAY', status: 'APPROVED' }] } : {})),
    totals: { workedMinutes: 540, overtimeMinutes: 60, nightMinutes: 0, holidayMinutes: 0, leaveDays: 1 },
  };
  const depts: DeptOption[] = [{ deptId: 10, name: '데모개발팀' }, { deptId: 11, name: '데모개발1파트' }];
  const teamDays = (worked: number, leaveAt: number | null): TeamDay[] => mine.days.map((d, i) => ({
    date: d.date, dayKind: d.dayKind, workedMinutes: d.dayKind === 'WORKDAY' && i < 4 && i !== leaveAt ? worked : null,
    overtimeMinutes: d.dayKind === 'WORKDAY' && i < 4 && i !== leaveAt ? worked - 480 : null,
    leaveName: i === leaveAt ? '연차' : null, leavePending: false, firstIn: null, lastOut: null, missingOut: false,
  }));
  return {
    async mine(m) { return structuredClone({ ...mine, month: m }); },
    async teamToday() {
      return structuredClone({
        date: '2099-03-04', deptId: 10, deptName: '데모개발팀', depts,
        counts: { WORKING: 1, DONE: 0, LEAVE: 1, NOT_IN: 1, OFF: 0 },
        employees: [
          { empId: 1, empNo: 'E0001', name: '데모사원', status: 'WORKING', firstIn: '2099-03-04T08:55:00', lastOut: null, leaveName: null },
          { empId: 2, empNo: 'E0002', name: '가상직원B', status: 'LEAVE', firstIn: null, lastOut: null, leaveName: '연차' },
          { empId: 3, empNo: 'E0003', name: '가상직원C', status: 'NOT_IN', firstIn: null, lastOut: null, leaveName: null },
        ],
      } satisfies TeamToday);
    },
    async teamMonth(_deptId, m) {
      return structuredClone({
        month: m, deptId: 10, deptName: '데모개발팀', depts,
        employees: [
          { empId: 1, empNo: 'E0001', name: '데모사원', days: teamDays(540, null), totals: { workedMinutes: 1620, overtimeMinutes: 180, nightMinutes: 0, holidayMinutes: 0, leaveDays: 0 } },
          { empId: 2, empNo: 'E0002', name: '가상직원B', days: teamDays(480, 2), totals: { workedMinutes: 960, overtimeMinutes: 0, nightMinutes: 0, holidayMinutes: 0, leaveDays: 1 } },
        ],
      } satisfies TeamMonth);
    },
    async exportTeamMonth(_deptId, m) {
      return { blob: new Blob(['﻿사번,성명,일자\r\n'], { type: 'text/csv' }), filename: `attendance-${m}.csv` };
    },
  };
}

export const attendanceStatusApi: AttendanceStatusApi = import.meta.env.VITE_API === 'mock' ? createMockAttendanceStatusApi() : httpAttendanceStatusApi;
