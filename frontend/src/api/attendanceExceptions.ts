/**
 * 근태 예외 신청(결근·지각·조퇴, #285). 백엔드: ExceptionRequestController (Spring), 응답 형식은 ExceptionRequestDtos 와 같다.
 * 간주(일정) 실적 직원이 신청하고 공통 결재(ATTENDANCE_EXCEPTION)로 승인되면 일별 실적에 반영된다.
 * 출퇴근 기록(타각) 정책인 날은 서버가 400 으로 돌려보낸다(그날은 근태 정정으로 처리).
 */
import { call } from './http';
import { REASON_MAX, type RequestStatus } from './overtime';

export type ExceptionKind = 'ABSENT' | 'LATE' | 'EARLY_LEAVE';
export const EXCEPTION_KIND_LABEL: Record<ExceptionKind, string> = { ABSENT: '결근', LATE: '지각', EARLY_LEAVE: '조퇴' };
/** 서버 CreateRequest 검증과 같은 범위(V093 ck_att_exc_req_minutes). */
export const MINUTES_MAX = 1440;

export interface ExceptionInput {
  workDate: string;
  kind: ExceptionKind;
  minutes: number | null;
  reason: string;
}

export interface ExceptionView {
  requestId: number;
  empId: number;
  workDate: string;
  kind: ExceptionKind;
  minutes: number | null;
  reason: string;
  status: RequestStatus;
  requestedAt: string;
  decidedAt: string | null;
  approvalId: number | null;
}

export interface ExceptionApi {
  mine(): Promise<ExceptionView[]>;
  create(input: ExceptionInput): Promise<ExceptionView>;
}

/** 화면 입력 검사. 서버가 다시 검사한다. */
export function validateException(i: ExceptionInput): string | null {
  if (!i.workDate) return '근무일을 입력해 주세요';
  if (i.kind !== 'ABSENT') {
    if (i.minutes === null || !Number.isInteger(i.minutes) || i.minutes < 1 || i.minutes > MINUTES_MAX) {
      return `지각·조퇴 분은 1~${MINUTES_MAX} 사이 정수로 입력해 주세요`;
    }
  }
  if (!i.reason.trim()) return '사유를 입력해 주세요';
  if (i.reason.trim().length > REASON_MAX) return `사유는 ${REASON_MAX}자 이내로 써 주세요`;
  return null;
}

export const toExceptionBody = (i: ExceptionInput) => ({
  workDate: i.workDate,
  kind: i.kind,
  minutes: i.kind === 'ABSENT' ? null : i.minutes,
  reason: i.reason.trim(),
});

export const httpExceptionApi: ExceptionApi = {
  mine: () => call('GET', '/attendance/exceptions/mine'),
  create: (input) => call('POST', '/attendance/exceptions', toExceptionBody(input)),
};

/** VITE_API=mock 데모용(서버 없이 목록에만 쌓는다). */
export function createMockExceptionApi(): ExceptionApi {
  const rows: ExceptionView[] = [];
  return {
    mine: async () => structuredClone(rows),
    create: async (input) => {
      const err = validateException(input);
      if (err) throw new Error(err);
      const body = toExceptionBody(input);
      const v: ExceptionView = {
        requestId: rows.length + 1, empId: 1, ...body, status: 'IN_PROGRESS',
        requestedAt: new Date().toISOString().slice(0, 19), decidedAt: null, approvalId: null,
      };
      rows.unshift(v);
      return structuredClone(v);
    },
  };
}

export const exceptionApi: ExceptionApi = import.meta.env.VITE_API === 'mock' ? createMockExceptionApi() : httpExceptionApi;
