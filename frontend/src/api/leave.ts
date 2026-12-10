/**
 * 휴가 신청·잔여 조회·팀 휴가 현황 API (#34). 백엔드: backend/ LeaveController (Spring). 응답 형식은 LeaveDtos 와 같다.
 *
 * - 휴가 종류는 근태코드 LEAVE_TYPE(GET /attendance-codes/LEAVE_TYPE)를 쓴다. 유급·차감·증빙·한도는 그 설정을 서버가 따른다.
 * - 잔여일수 초과, 휴일·휴무일만 있는 기간, 증빙 누락은 서버가 검사해 400 으로 돌려준다. 화면은 일수를 계산하지 않는다.
 * - 신청하면 공통 결재로 올라가고, 반려 사유는 결재함에서 필수로 받는다
 *   (연차 반려 = 사용자의 시기변경권 행사 기록, 근로기준법 제60조 제5항 단서).
 * - 일수는 서버가 분수 문자열("1", "0.5", "3/8")로 준다.
 */
import { call } from './http';
import { registerMockLeave } from './overtime';

export type LeaveUnit = 'DAY' | 'HALF_AM' | 'HALF_PM';
export type LeaveStatus = 'IN_PROGRESS' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN';

export const UNIT_LABEL: Record<LeaveUnit, string> = { DAY: '종일', HALF_AM: '오전 반차', HALF_PM: '오후 반차' };
export const LEAVE_STATUS_LABEL: Record<LeaveStatus, string> = { IN_PROGRESS: '결재 중', APPROVED: '승인', REJECTED: '반려', WITHDRAWN: '회수' };
export const LEAVE_STATUS_TONE: Record<LeaveStatus, 'blue' | 'green' | 'red' | 'neutral'> = {
  IN_PROGRESS: 'blue', APPROVED: 'green', REJECTED: 'red', WITHDRAWN: 'neutral',
};
export const LEAVE_REASON_MAX = 500;

export interface ProofUpload { fileName: string; contentBase64: string }
export interface LeaveInput {
  leaveTypeCode: string;
  unit: LeaveUnit;
  /** 'YYYY-MM-DD' */
  startDate: string;
  endDate: string;
  reason: string;
  proof?: ProofUpload | null;
  /** 출산 정보(출산전후휴가·배우자 출산휴가만, #36). 임신·출산 민감정보라 신청자·결재자·인사담당만 본다. */
  birth?: BirthInput | null;
}

/** 출산전후휴가 산전 분할 사유(근로기준법 시행령 제43조 제1항). NONE = 법정 사유 없음(회사 승인 필요). */
export type SplitReason = 'MISCARRIAGE_HISTORY' | 'AGE_40_OR_OVER' | 'MISCARRIAGE_RISK_DIAGNOSIS' | 'NONE';
export const SPLIT_REASON_LABEL: Record<SplitReason, string> = {
  MISCARRIAGE_HISTORY: '유산·사산 경험',
  AGE_40_OR_OVER: '청구 당시 만 40세 이상',
  MISCARRIAGE_RISK_DIAGNOSIS: '유산·사산 위험 진단서 제출',
  NONE: '법정 사유 없음',
};
export interface BirthInput {
  dueDate: string | null;
  birthDate: string | null;
  multipleBirth: boolean | null;
  premature: boolean | null;
  prenatalSplitReason: SplitReason | null;
}
/** 출산 정보를 받는 법정휴가 코드(V041). */
export const MATERNITY = 'MATERNITY';
export const SPOUSE_MATERNITY = 'SPOUSE_MATERNITY';
/** 이 화면에서 신청하는 법정휴가 코드(#36). */
export const STATUTORY_LEAVE_CODES = new Set([MATERNITY, SPOUSE_MATERNITY, 'MENSTRUAL', 'FAMILY_CARE']);

/** paid = 그날 유급 여부(법정휴가는 법정 유급 일수까지만 유급) */
export interface LeaveDayView { date: string; leaveKind: 'FULL_DAY' | 'HALF_DAY_AM' | 'HALF_DAY_PM'; leaveMinutes: number; days: string; paid?: boolean }
export interface LeaveView {
  requestId: number; empId: number; leaveTypeCode: string; leaveTypeName: string; processType: string; paid: boolean;
  unit: LeaveUnit; startDate: string; endDate: string; daysNum: number; daysDen: number; days: string; reason: string | null;
  status: LeaveStatus; rejectReason: string | null; hasProof: boolean; proofFileName: string | null;
  requestedAt: string; decidedAt: string | null; approvalId: number | null; leaveDays: LeaveDayView[];
  birth?: BirthInput | null;
}
export interface AnnualGrantView {
  accrualKind: string; grantDate: string; lastUsableDate: string; accrued: string; used: string; pending: string;
  remaining: string; usableToday: boolean;
}
export interface TypeUsageView {
  leaveTypeCode: string; leaveTypeName: string; processType: string; year: number; used: string;
  /** null = 한도 없음 */
  limit: string | null;
  remaining: string | null;
}
export interface BalanceView { empId: number; asOf: string; annualRemainingToday: string; grants: AnnualGrantView[]; types: TypeUsageView[] }
export interface TeamLeaveView {
  requestId: number; empId: number; empName: string; leaveTypeName: string; unit: LeaveUnit; startDate: string; endDate: string;
  status: LeaveStatus; leaveDates: string[];
}
export interface TeamView { deptId: number | null; from: string; to: string; leaves: TeamLeaveView[] }

export interface LeaveApi {
  create(input: LeaveInput): Promise<LeaveView>;
  list(empId: number, from: string, to: string): Promise<LeaveView[]>;
  balance(empId: number): Promise<BalanceView>;
  team(from: string, to: string, deptId?: number | null): Promise<TeamView>;
}

const q = encodeURIComponent;
export const httpLeaveApi: LeaveApi = {
  create: (input) => call('POST', '/attendance/leaves', {
    ...input, reason: input.reason.trim() || null, proof: input.proof ?? null, birth: input.birth ?? null,
  }),
  list: (empId, from, to) => call('GET', `/attendance/leaves?empId=${empId}&from=${q(from)}&to=${q(to)}`),
  balance: (empId) => call('GET', `/attendance/leaves/balance?empId=${empId}`),
  team: (from, to, deptId) => call('GET', `/attendance/leaves/team?from=${q(from)}&to=${q(to)}${deptId != null ? `&deptId=${deptId}` : ''}`),
};

/** 증빙 내려받기 주소(같은 출처 세션 쿠키로 받는다). */
export const proofUrl = (requestId: number) => `/api/attendance/leaves/${requestId}/proof`;

// ---- 입력·달력 계산(표시용) ----

/** 화면에서 먼저 막는 입력 검사. 일수·잔여·휴일 판정은 서버가 한다. */
export function validateLeave(input: LeaveInput): string | null {
  if (!input.leaveTypeCode) return '휴가 종류를 골라 주세요';
  if (!input.startDate || !input.endDate) return '기간을 입력해 주세요';
  if (input.endDate < input.startDate) return '종료일이 시작일보다 빠를 수 없어요';
  if (input.unit !== 'DAY' && input.startDate !== input.endDate) return '반차는 하루만 신청할 수 있어요';
  if (input.reason.length > LEAVE_REASON_MAX) return `사유는 ${LEAVE_REASON_MAX}자까지 쓸 수 있어요`;
  if (input.leaveTypeCode === MATERNITY && !input.birth?.dueDate) return '출산예정일을 입력해 주세요';
  if (input.leaveTypeCode === MATERNITY && input.birth?.premature && !input.birth.birthDate) return '미숙아 출산은 실제 출산일을 입력해 주세요';
  if (input.leaveTypeCode === SPOUSE_MATERNITY && !input.birth?.dueDate && !input.birth?.birthDate) return '배우자의 출산일이나 출산예정일을 입력해 주세요';
  return null;
}

/** 'YYYY-MM' 달의 첫날·마지막 날 */
export function monthRange(month: string): { from: string; to: string } {
  const [y, m] = month.split('-').map(Number);
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return { from: `${month}-01`, to: `${month}-${String(last).padStart(2, '0')}` };
}

/** 'YYYY-MM' 에 n 달 더하기 */
export function addMonths(month: string, n: number): string {
  const [y, m] = month.split('-').map(Number);
  const d = new Date(Date.UTC(y, m - 1 + n, 1));
  return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}`;
}

/** 달력 칸(일요일 시작). 앞쪽 빈칸은 null. */
export function calendarCells(month: string): (string | null)[] {
  const [y, m] = month.split('-').map(Number);
  const first = new Date(Date.UTC(y, m - 1, 1)).getUTCDay();
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  const cells: (string | null)[] = Array.from({ length: first }, () => null);
  for (let d = 1; d <= last; d++) cells.push(`${month}-${String(d).padStart(2, '0')}`);
  return cells;
}

/** 서울 기준 오늘 'YYYY-MM-DD' */
export function seoulToday(): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());
}

/** File → base64(데이터 URL 머리 제외) */
export function fileToBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(String(r.result).replace(/^data:[^,]*,/, ''));
    r.onerror = () => reject(new Error('파일을 읽지 못했어요'));
    r.readAsDataURL(file);
  });
}

// ---- 데모용 가짜 백엔드 ----

/**
 * 브라우저 안의 가짜 백엔드(VITE_API=mock). 잔여·일수 계산은 서버가 하므로 화면 확인용으로 단순하게 흉내만 낸다.
 * 일수는 주말을 빼고 세며 법정 공휴일·근무유형은 보지 않는다(실서버는 휴일 달력·근무유형으로 판정).
 */
export function createMockLeaveApi(
  me: { empId: number; name: string } = { empId: 1, name: '데모 사원' },
  /** 데모 결재함(api/overtime.ts)에 올리는 함수(#79). 없으면 결재 없이 결재 중으로만 남는다. */
  registerApproval?: (request: LeaveView, onStatus: (status: LeaveStatus, decidedAt: string) => void) => number,
): LeaveApi {
  const rows: LeaveView[] = [];
  let seq = 1;
  const weekdays = (from: string, to: string) => {
    const out: string[] = [];
    for (let d = new Date(`${from}T00:00:00Z`); d <= new Date(`${to}T00:00:00Z`); d.setUTCDate(d.getUTCDate() + 1)) {
      if (d.getUTCDay() !== 0 && d.getUTCDay() !== 6) out.push(d.toISOString().slice(0, 10));
    }
    return out;
  };
  return {
    async create(input) {
      const err = validateLeave(input);
      if (err) throw new Error(err);
      const dates = weekdays(input.startDate, input.endDate);
      if (dates.length === 0) throw new Error('신청 기간에 근무일이 없어요');
      const half = input.unit !== 'DAY';
      const r: LeaveView = {
        requestId: seq++, empId: me.empId, leaveTypeCode: input.leaveTypeCode, leaveTypeName: input.leaveTypeCode, processType: 'ANNUAL',
        paid: true, unit: input.unit, startDate: input.startDate, endDate: input.endDate, daysNum: half ? 1 : dates.length,
        daysDen: half ? 2 : 1, days: half ? '0.5' : String(dates.length), reason: input.reason.trim() || null, status: 'IN_PROGRESS',
        rejectReason: null, hasProof: !!input.proof, proofFileName: input.proof?.fileName ?? null, requestedAt: `${seoulToday()}T09:00:00`,
        decidedAt: null, approvalId: seq++, leaveDays: dates.map((date) => ({ date, leaveKind: input.unit === 'HALF_AM' ? 'HALF_DAY_AM' : input.unit === 'HALF_PM' ? 'HALF_DAY_PM' : 'FULL_DAY', leaveMinutes: half ? 240 : 480, days: half ? '0.5' : '1' })),
      };
      if (registerApproval) {
        r.approvalId = registerApproval(r, (status, decidedAt) => { r.status = status; r.decidedAt = decidedAt; });
      }
      rows.push(r);
      return structuredClone(r);
    },
    async list(_empId, from, to) {
      return structuredClone(rows.filter((r) => r.endDate >= from && r.startDate <= to)).reverse();
    },
    async balance(empId) {
      return { empId, asOf: seoulToday(), annualRemainingToday: '15', grants: [], types: [] };
    },
    async team(from, to) {
      return {
        deptId: 10, from, to, leaves: rows.filter((r) => r.endDate >= from && r.startDate <= to && (r.status === 'APPROVED' || r.status === 'IN_PROGRESS'))
          .map((r) => ({ requestId: r.requestId, empId: r.empId, empName: me.name, leaveTypeName: r.leaveTypeName, unit: r.unit,
            startDate: r.startDate, endDate: r.endDate, status: r.status, leaveDates: r.leaveDays.map((d) => d.date) })),
      };
    },
  };
}

export const leaveApi: LeaveApi = import.meta.env.VITE_API === 'mock' ? createMockLeaveApi(undefined, registerMockLeave) : httpLeaveApi;
