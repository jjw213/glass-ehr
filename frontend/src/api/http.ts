import { loadAppData } from './bootstrap';
import { ApiError, type Api, type TenantInfo } from './types';

/**
 * Talks to the server under /api. In dev, Vite proxies all of /api → Spring backend (8080, vite.config.ts).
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
 */
export function notifyIfUnauthorized(status: number, path: string) {
  if (status === 401 && path !== '/auth/login') onUnauthorized?.();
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
      // 서버 데이터는 늘 새로 받는다. 캐시 헤더가 없는 응답을 브라우저가 다시 쓰면 저장 직후 화면이 옛 값으로 남는다(2026-12-25)
      cache: 'no-store',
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
  // 로그인은 Spring(/api/auth/login, 세션 쿠키)만 쓴다(#76·#82: Node 서버 삭제).
  // 로그인 화면에서 고른 회사(#120). 법인은 로그인 본문과 그룹 관리자 전환 API 에서만 보낸다(docs/tenant-design.md 2장).
  login: async (enterCd, loginId, password) => { await call('POST', '/auth/login', { enterCd, loginId, password }); },
  switchEnter: async (enterCd) => { await call('POST', '/auth/switch-enter', { enterCd }); },
  logout: async () => { await call('POST', '/auth/logout'); },
  // 사용자·부서·홈 요약은 Spring(#77, api/bootstrap.ts). 휴가·결재는 api/leave.ts·api/overtime.ts 가 Spring 을 부른다(#79).
  bootstrap: () => loadAppData((path) => call('GET', path)),
  // 메시지(#80)는 Spring.
  threads: () => call('GET', '/threads'),
  messages: (threadId, beforeId) => call('GET', `/threads/${threadId}/messages${beforeId != null ? `?beforeId=${beforeId}` : ''}`),
  send: (threadId, text) => call('POST', `/threads/${threadId}/messages`, { text }),
  markRead: async (threadId) => { await call('POST', `/threads/${threadId}/read`); },
};
