import { useEffect, useState } from 'react';

/** matchMedia 가 없는 환경(테스트 jsdom 등)에서는 항상 false. */
const media = (query: string) => (typeof window !== 'undefined' && typeof window.matchMedia === 'function' ? window.matchMedia(query) : null);

export function useMediaQuery(query: string) {
  const [match, setMatch] = useState(() => media(query)?.matches ?? false);
  useEffect(() => {
    const mq = media(query);
    if (!mq) return;
    const on = () => setMatch(mq.matches);
    on();
    mq.addEventListener('change', on);
    return () => mq.removeEventListener('change', on);
  }, [query]);
  return match;
}

export const useIsMobile = () => useMediaQuery('(max-width: 899px)');
/**
 * 휴대폰 화면(#73): 좁은 화면 + 손가락 입력(coarse pointer). PC 창을 좁힌 경우는 휴대폰으로 보지 않는다.
 * 화면 판단은 표시용이고, 실제 거름은 서버의 정책·정확도 판정이 한다.
 */
export const usePhoneScreen = () => useMediaQuery('(max-width: 899px) and (pointer: coarse)');
export const usePrefersReducedMotion = () => useMediaQuery('(prefers-reduced-motion: reduce)');
