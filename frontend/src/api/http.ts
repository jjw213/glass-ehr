import { loadAppData } from './bootstrap';
import { ApiError, type Api, type TenantInfo } from './types';

/**
 * Talks to the server under /api. In dev, Vite proxies /api → Node server (4000),
 * except the Spring backend paths listed in vite.config.ts (공통코드 → 8080).
 *
 * 사용자는 로그인 세션 쿠키(GHR_SESSION, HttpOnly·SameSite=Lax)로 식별한다(#76, docs/auth-design.md 8장).
 * 화면은 X-Actor-Id 를 보내지 않는다. 상태를 바꾸는 요청의 CSRF 검사용으로 모든 요청에 아래 헤더를 붙인다.
 */
export const CSRF_HEADERS: Readonly<Record<string, string>> = { 'X-Requested-With': 'XMLHttpRequest' };
const EXPECTED_ENTER_HEADER = 'X-Expected-Enter';
let expectedEnterCd: string | null = null;
/** 화면에 적재된 법인을 서버가 가진 현재 법인과 대조해, 다른 탭의 오래된 쓰기를 막는다. */
export function setExpectedEnter(enterCd: string | null) { expectedEnterCd = enterCd; }
/** JSON 이 아닌 요청(파일 올리기·내려받기)에 붙일 헤더. */
export function csrfHeader(): Record<string, string> {
  return { ...CSRF_HEADERS, ...(expectedEnterCd ? { [EXPECTED_ENTER_HEADER]: expectedEnterCd } : {}) };
}

let onUnauthorized: (() => void) | null = null;
/** 세션이 끝나 API 가 401 을 주면 부를 함수(로그인 화면으로 돌아가기). 로그인 요청 자체의 401 은 부르지 않는다. */
export function setUnauthorizedHandler(fn: (() => void) | null) { onUnauthorized = fn; }
/**
 * 로그인 요청이 아닌 API 가 401 을 주면 세션 만료로 보고 처리한다.
 * Node /bootstrap 의 401 은 제외한다: 새 법인 첫 관리자처럼 Node 에 없는 Spring 전용 계정은 Node 세션이 없다(#130).
 * Spring 세션 만료는 같이 부르는 /auth/me 의 401 로 알아챈다.
 */
export function notifyIfUnauthorized(status: number, path: string) {
  if (status === 401 && path !== '/auth/login' && path !== '/login' && path !== '/bootstrap') onUnauthorized?.();
}

/** 지원 전환이 서버에서 끝났다(만료·권한 변경, docs/support-login-design.md 2.4). 요청은 실행되지 않았다. */
export const SUPPORT_ENDED = 'SUPPORT_ENDED';
/** 서버가 전환 중이라 막은 동작(403, 3.2). */
export const SUPPORT_BLOCKED = 'SUPPORT_BLOCKED';
const defaultSupportEndedHandler = () => window.location.assign(window.location.pathname);
let onSupportEnded: () => void = defaultSupportEndedHandler;
/** 409 SUPPORT_ENDED 를 받으면 부를 함수. 기본은 화면 전체를 다시 불러 관리자 본인 화면으로 돌아간다. */
export function setSupportEndedHandler(fn: (() => void) | null) { onSupportEnded = fn ?? defaultSupportEndedHandler; }

/**
 * body 가 문자열이면 JSON 으로 바꾸지 않고 그대로 보낸다(예: 공휴일 CSV — Content-Type 은 extraHeaders 로).
 * 204(본문 없음)는 undefined 를 돌려준다.
 */
export async function call<T>(method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, body?: unknown, extraHeaders?: Record<string, string>): Promise<T> {
  const hasBody = method !== 'GET' && method !== 'DELETE';
  const headers: Record<string, string> = {
    ...(hasBody ? { 'Content-Type': 'application/json' } : {}),
    ...CSRF_HEADERS,
    ...(expectedEnterCd ? { [EXPECTED_ENTER_HEADER]: expectedEnterCd } : {}),
    ...extraHeaders,
  };
  let res: Response;
  try {
    res = await fetch('/api' + path, {
      method,
      credentials: 'same-origin',
      headers,
      body: hasBody ? (typeof body === 'string' ? body : JSON.stringify(body ?? {})) : undefined,
    });
  } catch {
    throw new ApiError(0, '서버에 연결할 수 없어요. 서버가 켜져 있는지 확인해 주세요');
  }
  if (!res.ok) {
    let msg = `요청에 실패했어요 (${res.status})`;
    let code: string | undefined;
    try {
      const b = (await res.json()) as { error?: string; code?: string };
      msg = b.error ?? msg;
      code = b.code;
    } catch { /* not JSON */ }
    notifyIfUnauthorized(res.status, path);
    if (res.status === 409 && code === SUPPORT_ENDED) onSupportEnded();
    throw new ApiError(res.status, msg, code);
  }
  if (res.status === 204) return undefined as T;
  return res.json() as Promise<T>;
}

export const httpApi: Api = {
  mode: 'http',
  enterCompanies: () => call('GET', '/enter-companies'),
  // 204(식별 전) → null
  currentTenant: async () => (await call<TenantInfo | undefined>('GET', '/auth/tenant')) ?? null,
  enterTenantCode: (code) => call('POST', '/auth/tenant', { code }),
  clearTenant: () => call('DELETE', '/auth/tenant'),
  // 로그인은 Spring(/api/auth/login, 세션 쿠키)이 정한다(#76). 홈 화면 데이터(/api/bootstrap 등)가 아직 Node 서버라
  // 옮기는 동안만 같은 아이디·비밀번호로 Node 에도 로그인한다. Node 경로를 모두 옮기면 두 번째 호출을 지운다.
  login: async (enterCd, loginId, password) => {
    // 로그인 화면에서 고른 회사(#120). 법인은 로그인 본문과 그룹 관리자 전환 API 에서만 보낸다(docs/tenant-design.md 2장).
    await call('POST', '/auth/login', { enterCd, loginId, password });
    try {
      await call('POST', '/login', { loginId, password });
    } catch (e) {
      // Node 에 없는 계정(새 법인 첫 관리자 등 Spring 전용, #130)은 Node 가 401 을 준다. Spring 인증은 이미 통과했으므로
      // Node 세션 없이 들어간다(Node 데이터인 결재·휴가 목록은 빈 채로, api/bootstrap.ts). 그 밖의 실패는 Spring 세션을 되돌린다.
      if (e instanceof ApiError && e.status === 401) return;
      try { await call('POST', '/auth/logout'); } catch { /* 이미 끝남 */ }
      throw e;
    }
  },
  switchEnter: async (enterCd) => { await call('POST', '/auth/switch-enter', { enterCd }); },
  logout: async () => {
    const results = await Promise.allSettled([call('POST', '/auth/logout'), call('POST', '/logout')]);
    const failed = results.find((r): r is PromiseRejectedResult => r.status === 'rejected');
    if (failed) throw failed.reason;
  },
  // 사용자·부서·홈 요약은 Spring, 나머지는 아직 Node /api/bootstrap(#77, api/bootstrap.ts)
  bootstrap: () => loadAppData((path) => call('GET', path)),
  addLeave: (input) => call('POST', '/leaves', input),
  decide: (id, action) => call('POST', `/approvals/${encodeURIComponent(id)}/${action}`),
  // 메시지(#80)는 Spring.
  threads: () => call('GET', '/threads'),
  messages: (threadId, beforeId) => call('GET', `/threads/${threadId}/messages${beforeId != null ? `?beforeId=${beforeId}` : ''}`),
  send: (threadId, text) => call('POST', `/threads/${threadId}/messages`, { text }),
  markRead: async (threadId) => { await call('POST', `/threads/${threadId}/read`); },
};
