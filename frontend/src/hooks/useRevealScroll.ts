import { useEffect, useRef } from 'react';

/**
 * 버튼을 눌러 아래쪽에 목록·상세가 새로 열리면 그 자리로 화면을 옮긴다(근무 집계 '날짜 보기', 역할 '사번 보기' 등).
 * key 가 비어 있지 않은 값으로 바뀔 때마다 ref 를 단 요소가 화면 위쪽에 오도록 스크롤한다.
 * 움직임 줄이기 설정이면 부드럽게 넘기지 않고 바로 옮긴다. jsdom 처럼 scrollIntoView 가 없으면 아무것도 안 한다.
 */
export function useRevealScroll<T extends HTMLElement = HTMLDivElement>(key: unknown) {
  const ref = useRef<T>(null);
  useEffect(() => {
    if (key === null || key === undefined || key === '' || key === false) return;
    const id = requestAnimationFrame(() => {
      const el = ref.current;
      if (!el || typeof el.scrollIntoView !== 'function') return;
      const reduce = typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      el.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'start' });
    });
    return () => cancelAnimationFrame(id);
  }, [key]);
  return ref;
}
