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
  candidates(q: string): Promise<SupportCandidate[]>;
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

/** 전환을 시작·종료한 뒤 화면 전체를 새로 불러온다(세션 사용자가 바뀌므로). 주소의 화면(#해시)은 홈으로. */
export function reloadApp() {
  window.location.assign(window.location.pathname);
}
