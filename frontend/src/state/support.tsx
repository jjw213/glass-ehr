import { createContext, useContext } from 'react';
import type { SupportStatus } from '../api/supportLogin';

/**
 * 지원 전환 상태(#199). AppShell 이 /api/auth/me 의 support 로 채운다. 전환 중이 아니면 null.
 * 스토어 밖(단독 테스트)에서 쓰는 화면도 깨지지 않게 기본값을 null 로 둔 컨텍스트다.
 */
export const SupportCtx = createContext<SupportStatus | null>(null);

export const useSupport = () => useContext(SupportCtx);

/** 서버 403 SUPPORT_BLOCKED 와 같은 안내(AuthInterceptor). 화면 버튼 비활성화는 보조이고 실제로는 서버가 막는다. */
export const SUPPORT_BLOCKED_REASON = '지원 전환 중에는 할 수 없는 작업이에요';

/** 전환 중이면 막힌 이유, 아니면 null. 버튼의 disabled·title 과 안내 문구에 쓴다. */
export function useSupportBlocked(): string | null {
  return useSupport() ? SUPPORT_BLOCKED_REASON : null;
}

/** 막힌 버튼 옆에 이유를 보인다. 전환 중이 아니면 아무것도 그리지 않는다. */
export function SupportBlockedNote() {
  const reason = useSupportBlocked();
  return reason ? <p className="muted sm support-blocked" role="note">{reason}</p> : null;
}
