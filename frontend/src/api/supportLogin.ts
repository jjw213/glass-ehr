import { call } from './http';

/**
 * 사용자 지원 전환(#197·#199, docs/support-login-design.md 2·5장).
 * 관리자(actor)가 대상자(subject)의 화면을 보는 기능. 막는 동작·권한 검사는 서버가 하고, 화면은 보조로 버튼을 끈다.
 */

/** Spring /api/auth/me 의 support, GET /api/support-login/current. remainingSeconds 는 서버가 계산한 남은 초. */
export interface SupportStatus {
  actorLoginId: string; actorName: string; subjectLoginId: string; subjectName: string;
  expiresAt: string; remainingSeconds: number;
}

/** GET /api/support-login/candidates: 전환할 수 있는 사용자(권한이 관리자보다 좁은 같은 법인 사용자). */
export interface SupportCandidate { loginId: string; empId: number; empNo: string; name: string }

/** 이름·사번은 맞았지만 빠진 사원 수(이유별). 빠진 사람의 이름·아이디는 서버가 주지 않는다(#243). */
export interface SupportExcluded { reason: 'NOT_LOWER' | 'FORBIDDEN_TARGET' | 'NO_ACCOUNT' | 'RETIRED'; label: string; count: number }
export interface SupportCandidateResult { candidates: SupportCandidate[]; excluded: SupportExcluded[] }

/** GET /api/support-login/eligibility: 관리자 본인이 전환할 수 있는지. 안 되면 이유와 다음 할 일. */
export interface SupportEligibility { eligible: boolean; reason: string | null; nextStep: string | null }

/** 전환 한 번. endedAt 이 null 이면 진행 중. endReason: MANUAL·EXPIRED·LOGOUT·ROLE_CHANGED. */
export interface SupportSession {
  supportId: number; actorLoginId: string; actorName: string; subjectLoginId: string; subjectName: string;
  reason: string; startedAt: string; expiresAt: string; endedAt: string | null; endReason: string | null;
}

/** 전환 중 데이터 변경 요청 한 건. changeSummary 는 서버가 마스킹해 저장한 요약. */
export interface SupportAction {
  actedAt: string; httpMethod: string; apiPattern: string; targetType: string | null; targetId: string | null;
  result: 'SUCCESS' | 'FAILED' | 'BLOCKED'; httpStatus: number | null; changeSummary: string | null;
}

/** 전환 중 민감정보 열람 한 건. source: PRIVACY(개인정보 조회 로그)·RRN(주민번호 열람). */
export interface SupportAccess {
  accessedAt: string; source: 'PRIVACY' | 'RRN'; item: string; action: string; targetEmpId: number | null; result: string;
}

export interface SupportDetail { session: SupportSession; actions: SupportAction[]; accesses: SupportAccess[] }
export interface SupportSessionPage { from: string; to: string; rows: SupportSession[]; truncated: boolean }
export interface SupportSearchQuery { from: string; to: string; actorLoginId: string; subjectLoginId: string }

export interface SupportLoginApi {
  eligibility(): Promise<SupportEligibility>;
  candidates(q: string): Promise<SupportCandidateResult>;
  start(subjectLoginId: string, reason: string): Promise<void>;
  end(): Promise<void>;
  /** 내가 대상자인 전환 목록·상세(로그인만, 남의 것은 404). */
  mine(): Promise<SupportSession[]>;
  myDetail(id: number): Promise<SupportDetail>;
  /** 법인 전체 전환 기록(PRIVACY_LOG_READ). */
  search(q: SupportSearchQuery): Promise<SupportSessionPage>;
  detail(id: number): Promise<SupportDetail>;
}

/** 서버의 시작 사유 최소 글자 수와 같다(SupportLoginService). 화면 안내용, 검사는 서버가 한다. */
export const MIN_REASON_LENGTH = 5;

export const supportLoginApi: SupportLoginApi = {
  eligibility: () => call('GET', '/support-login/eligibility'),
  candidates: (q) => call('GET', `/support-login/candidates?q=${encodeURIComponent(q)}`),
  start: async (subjectLoginId, reason) => { await call('POST', '/support-login', { subjectLoginId, reason }); },
  end: () => call('POST', '/support-login/end'),
  mine: () => call('GET', '/me/support-logins'),
  myDetail: (id) => call('GET', `/me/support-logins/${id}`),
  search: (q) => {
    const p = new URLSearchParams();
    (Object.keys(q) as (keyof SupportSearchQuery)[]).forEach((k) => { if (q[k].trim()) p.set(k, q[k].trim()); });
    return call('GET', `/admin/support-logins?${p.toString()}`);
  },
  detail: (id) => call('GET', `/admin/support-logins/${id}`),
};

export const END_REASON_LABEL: Record<string, string> = {
  MANUAL: '관리자가 종료', EXPIRED: '시간 만료', LOGOUT: '로그아웃', ROLE_CHANGED: '권한 변경으로 종료',
};
export const ACTION_RESULT_LABEL: Record<string, string> = { SUCCESS: '완료', FAILED: '실패', BLOCKED: '막힘' };

/** 남은 초 → 'm:ss'. 음수는 0. */
export function formatRemaining(sec: number): string {
  const s = Math.max(0, Math.floor(sec));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}
