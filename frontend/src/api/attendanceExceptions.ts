/**
 * 근태 예외 신청(결근·지각·조퇴·외출, #285·#286). 백엔드: ExceptionRequestController (Spring), 응답 형식은 ExceptionRequestDtos 와 같다.
 * 간주(일정) 실적 직원이 신청하고 공통 결재(ATTENDANCE_EXCEPTION)로 승인되면 일별 실적에 반영된다.
 * 구분은 근태코드(ATTENDANCE_TYPE) 중 처리방식이 결근·지각·조퇴·외출인 코드이고, 회사가 이름을 정한다.
 * 출퇴근 기록(타각) 정책인 날은 서버가 400 으로 돌려보낸다(그날은 근태 정정으로 처리).
 * 승인된 신청은 취소 결재(ATTENDANCE_EXCEPTION_CANCEL)로 없앤다. 근태 담당자는 같은 법인 사원 대신 등록할 수 있다.
 */
import { call } from './http';
import { REASON_MAX, type RequestStatus } from './overtime';

export type ExceptionKind = 'ABSENT' | 'LATE' | 'EARLY_LEAVE' | 'OUTING';
/** 처리방식 이름(코드 이름이 없을 때만 쓴다). */
export const EXCEPTION_KIND_LABEL: Record<ExceptionKind, string> = { ABSENT: '결근', LATE: '지각', EARLY_LEAVE: '조퇴', OUTING: '외출' };
/** 서버 CreateRequest 검증과 같은 범위(V103 ck_att_exc_req_minutes). */
export const MINUTES_MAX = 1440;

export type ExceptionStatus = RequestStatus | 'CANCELED';
export const EXCEPTION_STATUS_LABEL: Record<'CANCELED', string> = { CANCELED: '취소됨' };

export interface CodeOption { code: string; name: string; kind: ExceptionKind }

export interface ExceptionInput {
  /** 대리 등록 대상 사원(근태 담당자만). 본인 신청이면 null. */
  empId: number | null;
  workDate: string;
  code: string;
  kind: ExceptionKind;
  minutes: number | null;
  /** 근무일 다음 날에 외출을 시작하는지 여부. */
  outingNextDay: boolean;
  outingStart: string;
  outingEnd: string;
  reason: string;
}

export interface ExceptionView {
  requestId: number;
  empId: number;
  workDate: string;
  code: string;
  kind: ExceptionKind;
  minutes: number | null;
  outingStartMin: number | null;
  outingEndMin: number | null;
  reason: string;
  status: ExceptionStatus;
  requestedAt: string;
  decidedAt: string | null;
  approvalId: number | null;
  registeredBy: string | null;
  cancelStatus: RequestStatus | null;
}

/** 취소 결재 문서 상세(결재함). request 는 취소할 원 신청. */
export interface ExceptionCancelView {
  cancelId: number;
  reason: string;
  status: RequestStatus;
  requestedBy: string;
  requestedAt: string;
  decidedAt: string | null;
  request: ExceptionView;
}

export interface ExceptionApi {
  codes(): Promise<CodeOption[]>;
  mine(): Promise<ExceptionView[]>;
  /** 대리 등록한 사원의 신청(근태 담당자). */
  ofEmployee(empId: number): Promise<ExceptionView[]>;
  create(input: ExceptionInput): Promise<ExceptionView>;
  cancel(requestId: number, reason: string): Promise<void>;
}

const hm = (v: string): number | null => {
  const m = /^(\d{2}):(\d{2})$/.exec(v);
  if (!m) return null;
  const h = Number(m[1]);
  const min = Number(m[2]);
  return h < 24 && min < 60 ? h * 60 + min : null;
};

/** 외출 시각을 근무일 0시부터 분으로(근무일에 시작하고 끝이 시작 이하면 다음 날 종료). */
export function outingMinutes(start: string, end: string, nextDay = false): [number, number] | null {
  const s = hm(start);
  const e = hm(end);
  if (s === null || e === null) return null;
  if (nextDay) return e > s ? [s + 1440, e + 1440] : null;
  return [s, e > s ? e : e + 1440];
}

export const fmtMin = (m: number) => {
  const day = m >= 1440 ? '다음 날 ' : '';
  const r = m % 1440;
  return `${day}${String(Math.floor(r / 60)).padStart(2, '0')}:${String(r % 60).padStart(2, '0')}`;
};

/** 화면 입력 검사. 서버가 다시 검사한다. */
export function validateException(i: ExceptionInput): string | null {
  if (!i.workDate) return '근무일을 입력해 주세요';
  if (!i.code) return '구분을 골라 주세요';
  if (i.kind === 'LATE' || i.kind === 'EARLY_LEAVE') {
    if (i.minutes === null || !Number.isInteger(i.minutes) || i.minutes < 1 || i.minutes > MINUTES_MAX) {
      return `지각·조퇴 분은 1~${MINUTES_MAX} 사이 정수로 입력해 주세요`;
    }
  }
  if (i.kind === 'OUTING' && !outingMinutes(i.outingStart, i.outingEnd, i.outingNextDay)) {
    if (i.outingNextDay && hm(i.outingStart) !== null && hm(i.outingEnd) !== null) {
      return '다음 날 시작하는 외출은 같은 날 시작보다 늦게 끝나야 해요';
    }
    return '외출 시작·끝 시각을 입력해 주세요';
  }
  if (!i.reason.trim()) return '사유를 입력해 주세요';
  if (i.reason.trim().length > REASON_MAX) return `사유는 ${REASON_MAX}자 이내로 써 주세요`;
  return null;
}

export const toExceptionBody = (i: ExceptionInput) => {
  const outing = i.kind === 'OUTING' ? outingMinutes(i.outingStart, i.outingEnd, i.outingNextDay) : null;
  return {
    empId: i.empId,
    workDate: i.workDate,
    code: i.code,
    minutes: i.kind === 'LATE' || i.kind === 'EARLY_LEAVE' ? i.minutes : null,
    outingStartMin: outing ? outing[0] : null,
    outingEndMin: outing ? outing[1] : null,
    reason: i.reason.trim(),
  };
};

export const httpExceptionApi: ExceptionApi = {
  codes: () => call('GET', '/attendance/exceptions/codes'),
  mine: () => call('GET', '/attendance/exceptions/mine'),
  ofEmployee: (empId) => call('GET', `/attendance/exceptions/proxy?empId=${empId}`),
  create: (input) => call('POST', input.empId === null ? '/attendance/exceptions' : '/attendance/exceptions/proxy',
    toExceptionBody(input)),
  cancel: (requestId, reason) => call('POST', `/attendance/exceptions/${requestId}/cancel`, { reason: reason.trim() }),
};

export const DEFAULT_CODES: CodeOption[] = (Object.keys(EXCEPTION_KIND_LABEL) as ExceptionKind[])
  .map((k) => ({ code: k, name: EXCEPTION_KIND_LABEL[k], kind: k }));

/** VITE_API=mock 데모용(서버 없이 목록에만 쌓는다). */
export function createMockExceptionApi(): ExceptionApi {
  const rows: ExceptionView[] = [];
  return {
    codes: async () => structuredClone(DEFAULT_CODES),
    mine: async () => structuredClone(rows.filter((r) => r.registeredBy === null)),
    ofEmployee: async (empId) => structuredClone(rows.filter((r) => r.empId === empId)),
    create: async (input) => {
      const err = validateException(input);
      if (err) throw new Error(err);
      const { empId, ...body } = toExceptionBody(input);
      const v: ExceptionView = {
        requestId: rows.length + 1, empId: empId ?? 1, ...body, kind: input.kind, status: 'IN_PROGRESS',
        requestedAt: new Date().toISOString().slice(0, 19), decidedAt: null, approvalId: null,
        registeredBy: empId === null ? null : 'admin', cancelStatus: null,
      };
      rows.unshift(v);
      return structuredClone(v);
    },
    cancel: async (requestId, reason) => {
      const r = rows.find((x) => x.requestId === requestId);
      if (!r || r.status !== 'APPROVED') throw new Error('승인된 신청만 취소할 수 있어요');
      if (!reason.trim()) throw new Error('취소 사유를 입력해 주세요');
      r.cancelStatus = 'IN_PROGRESS';
    },
  };
}

export const exceptionApi: ExceptionApi = import.meta.env.VITE_API === 'mock' ? createMockExceptionApi() : httpExceptionApi;
