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

// ---- 타각 기록(#394) ----

export type GeoStatus = 'INSIDE' | 'OUTSIDE' | 'UNCERTAIN' | 'NO_CONSENT' | 'UNAVAILABLE' | 'NO_SITE';
export type PunchSourceFilter = 'WEB' | 'MOBILE' | 'IMPORT';
export type PunchCheck = 'DUPLICATE_IN' | 'OUT_WITHOUT_IN' | 'ANY';

/** 찾기 조건. 기간은 최대 1개월(서버 검사). empId 를 주면 그 사원만. */
export interface PunchQuery {
  from: string; to: string; deptId?: number | null; empId?: number | null;
  source?: PunchSourceFilter | null; geo?: GeoStatus[]; check?: PunchCheck | null;
}

/** 타각 한 건. 좌표 원문(위도·경도)은 서버가 주지 않는다. */
export interface PunchRow {
  punchId: number; empId: number; empNo: string; empName: string; deptName: string | null;
  workDate: string; punchedAt: string; type: 'IN' | 'OUT'; source: string;
  geoStatus: GeoStatus | null; distanceM: number | null; accuracyM: number | null;
  mocked: boolean; check: string | null; corrected: boolean;
}

/** scope: ALL(법인 전체)·DEPT(맡은 부서)·SELF(본인). */
export interface PunchPage { rows: PunchRow[]; total: number; page: number; pageSize: number; scope: 'ALL' | 'DEPT' | 'SELF'; depts: DeptOption[] }

/**
 * 타각 한 건의 좌표 원문(#395). status: AVAILABLE(좌표 있음)·PURGED(보관 기간이 지나 지워짐)·NONE(좌표가 없는 타각).
 * distanceM 은 타각 때 판정한 사업장 기준점까지 거리.
 */
export interface PunchLocation {
  punchId: number; empId: number; status: 'AVAILABLE' | 'PURGED' | 'NONE';
  latitude: number | null; longitude: number | null; accuracyM: number | null; measuredAt: string | null; distanceM: number | null;
  /** #448: 회사 설정 '타각 위치 지도 표시'가 켜졌고 좌표가 있을 때만 true. 이때만 지도·외부 지도 앱 버튼을 보인다. */
  mapEnabled: boolean;
  /** 그 근무일 판정에 쓴 사업장 기준점·허용 반경(지도가 켜졌고 등록돼 있을 때만). */
  site: { latitude: number; longitude: number; radiusM: number } | null;
}

export interface AttendanceStatusApi {
  /** 좌표 열람(#395). 다른 사람 타각은 사유 필수(2~200자)·PUNCH_LOCATION_VIEW, 열 때마다 서버가 조회 기록을 남긴다. */
  punchLocation(punchId: number, reason: string | null): Promise<PunchLocation>;
  mine(month: string): Promise<MyMonth>;
  teamToday(deptId: number | null): Promise<TeamToday>;
  teamMonth(deptId: number | null, month: string): Promise<TeamMonth>;
  exportTeamMonth(deptId: number | null, month: string): Promise<DownloadedFile>;
  punches(q: PunchQuery, page: number): Promise<PunchPage>;
  exportPunches(q: PunchQuery): Promise<DownloadedFile>;
}

const deptQuery = (deptId: number | null) => (deptId == null ? '' : `deptId=${deptId}&`);

/** 찾기 조건 → 쿼리 문자열(빈 값은 뺀다). */
export function punchQueryString(q: PunchQuery): string {
  const p = new URLSearchParams({ from: q.from, to: q.to });
  if (q.deptId != null) p.set('deptId', String(q.deptId));
  if (q.empId != null) p.set('empId', String(q.empId));
  if (q.source) p.set('source', q.source);
  q.geo?.forEach((g) => p.append('geo', g));
  if (q.check) p.set('check', q.check);
  return p.toString();
}

export const httpAttendanceStatusApi: AttendanceStatusApi = {
  punchLocation: (punchId, reason) => call('POST', `/attendance/status/punches/${punchId}/location`, { reason }),
  mine: (month) => call('GET', `/attendance/status/me?month=${month}`),
  teamToday: (deptId) => call('GET', `/attendance/status/team/today${deptId == null ? '' : `?deptId=${deptId}`}`),
  teamMonth: (deptId, month) => call('GET', `/attendance/status/team/month?${deptQuery(deptId)}month=${month}`),
  exportTeamMonth: (deptId, month) =>
    download(`/attendance/status/team/month/export?${deptQuery(deptId)}month=${month}`, `attendance-${month}.csv`),
  punches: (q, page) => call('GET', `/attendance/status/punches?${punchQueryString(q)}&page=${page}`),
  exportPunches: (q) => download(`/attendance/status/punches/export?${punchQueryString(q)}`, `punches-${q.from}-${q.to}.csv`),
};

export const GEO_LABEL: Record<GeoStatus, string> = {
  INSIDE: '반경 안', OUTSIDE: '반경 밖', UNCERTAIN: '정확도 미달', NO_CONSENT: '동의 없음', UNAVAILABLE: '위치 못 받음', NO_SITE: '사업장 좌표 없음',
};
export const SOURCE_LABEL: Record<string, string> = { WEB: '웹', MOBILE_WEB: '휴대폰', IOS: '휴대폰 앱', ANDROID: '휴대폰 앱', IMPORT: '외부 가져오기' };
export const CHECK_LABEL: Record<string, string> = { DUPLICATE_IN: '중복 출근', OUT_WITHOUT_IN: '출근 없는 퇴근' };

/** 그 날짜가 속한 주(월~일)의 첫날·끝날. "YYYY-MM-DD" */
export function weekOf(date: string): { from: string; to: string } {
  const d = new Date(`${date}T00:00:00Z`);
  const back = (d.getUTCDay() + 6) % 7;
  const iso = (t: number) => new Date(t).toISOString().slice(0, 10);
  const mon = d.getTime() - back * 86400000;
  return { from: iso(mon), to: iso(mon + 6 * 86400000) };
}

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
    async punches(q, page) {
      const rows = mockPunches.filter((r) => matchPunch(r, q));
      return structuredClone({ rows: rows.slice(page * 50, page * 50 + 50), total: rows.length, page, pageSize: 50, scope: 'ALL', depts } satisfies PunchPage);
    },
    async exportPunches(q) {
      const rows = mockPunches.filter((r) => matchPunch(r, q));
      const csv = ['﻿근무일,시각,사번,성명,구분,출처,GPS 판정,거리(m),정확도(m)',
        ...rows.map((r) => [r.workDate, r.punchedAt.replace('T', ' '), r.empNo, r.empName, r.type === 'IN' ? '출근' : '퇴근',
          SOURCE_LABEL[r.source] ?? r.source, r.geoStatus ? GEO_LABEL[r.geoStatus] : '', r.distanceM ?? '', r.accuracyM ?? ''].join(','))].join('\r\n');
      return { blob: new Blob([csv], { type: 'text/csv' }), filename: `punches-${q.from}-${q.to}.csv` };
    },
    async punchLocation(punchId) {
      const r = mockPunches.find((p) => p.punchId === punchId);
      if (!r || r.accuracyM == null) {
        return { punchId, empId: r?.empId ?? 0, status: 'NONE', latitude: null, longitude: null, accuracyM: null, measuredAt: null, distanceM: null, mapEnabled: false, site: null } satisfies PunchLocation;
      }
      // 데모: 퇴근 기록은 보관 기간이 지나 지워진 것으로 보여 준다. 좌표는 명백한 가짜 값(바다 한가운데)
      if (r.type === 'OUT') {
        return { punchId, empId: r.empId, status: 'PURGED', latitude: null, longitude: null, accuracyM: r.accuracyM, measuredAt: r.punchedAt, distanceM: r.distanceM, mapEnabled: false, site: null } satisfies PunchLocation;
      }
      // 데모 법인은 지도 설정 기본값(끔)과 같이 지도 없이 보여 준다(#448)
      return { punchId, empId: r.empId, status: 'AVAILABLE', latitude: 1.234567, longitude: 2.345678, accuracyM: r.accuracyM, measuredAt: r.punchedAt, distanceM: r.distanceM, mapEnabled: false, site: null } satisfies PunchLocation;
    },
  };
}

/** 데모용 타각 기록(가짜 사람·2099년). 하루 여러 번·웹/휴대폰·반경 밖·정확도 미달이 섞여 있다. */
const mockPunches: PunchRow[] = [
  { punchId: 1, empId: 1, empNo: 'E0001', empName: '데모사원', deptName: '데모개발팀', workDate: '2099-03-02', punchedAt: '2099-03-02T08:55:00', type: 'IN', source: 'WEB', geoStatus: null, distanceM: null, accuracyM: null, mocked: false, check: null, corrected: false },
  { punchId: 2, empId: 1, empNo: 'E0001', empName: '데모사원', deptName: '데모개발팀', workDate: '2099-03-02', punchedAt: '2099-03-02T09:10:00', type: 'IN', source: 'MOBILE_WEB', geoStatus: 'INSIDE', distanceM: 40, accuracyM: 15, mocked: false, check: 'DUPLICATE_IN', corrected: false },
  { punchId: 3, empId: 1, empNo: 'E0001', empName: '데모사원', deptName: '데모개발팀', workDate: '2099-03-02', punchedAt: '2099-03-02T19:05:00', type: 'OUT', source: 'MOBILE_WEB', geoStatus: 'OUTSIDE', distanceM: 850, accuracyM: 20, mocked: false, check: null, corrected: false },
  { punchId: 4, empId: 2, empNo: 'E0002', empName: '가상직원B', deptName: '데모개발1파트', workDate: '2099-03-02', punchedAt: '2099-03-02T08:40:00', type: 'IN', source: 'ANDROID', geoStatus: 'UNCERTAIN', distanceM: 120, accuracyM: 300, mocked: true, check: null, corrected: false },
  { punchId: 5, empId: 2, empNo: 'E0002', empName: '가상직원B', deptName: '데모개발1파트', workDate: '2099-03-02', punchedAt: '2099-03-02T18:00:00', type: 'OUT', source: 'WEB', geoStatus: null, distanceM: null, accuracyM: null, mocked: false, check: null, corrected: true },
];

function matchPunch(r: PunchRow, q: PunchQuery): boolean {
  if (r.workDate < q.from || r.workDate > q.to) return false;
  if (q.empId != null && r.empId !== q.empId) return false;
  if (q.source === 'WEB' && r.source !== 'WEB') return false;
  if (q.source === 'MOBILE' && !['MOBILE_WEB', 'IOS', 'ANDROID'].includes(r.source)) return false;
  if (q.source === 'IMPORT' && r.source !== 'IMPORT') return false;
  if (q.geo?.length && !(r.geoStatus && q.geo.includes(r.geoStatus))) return false;
  if (q.check === 'ANY' ? !r.check : q.check ? r.check !== q.check : false) return false;
  return true;
}

export const attendanceStatusApi: AttendanceStatusApi = import.meta.env.VITE_API === 'mock' ? createMockAttendanceStatusApi() : httpAttendanceStatusApi;
