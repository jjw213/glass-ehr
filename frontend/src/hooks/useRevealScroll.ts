import { useEffect, useRef } from 'react';

/** 세로로 스크롤되는 가장 가까운 조상(모달 본문 등). 없으면 null(문서 전체가 스크롤된다). */
function scrollParent(el: HTMLElement): HTMLElement | null {
  for (let p = el.parentElement; p && p !== document.body && p !== document.documentElement; p = p.parentElement) {
    const oy = getComputedStyle(p).overflowY;
    if ((oy === 'auto' || oy === 'scroll') && p.scrollHeight > p.clientHeight) return p;
  }
  return null;
}

/**
 * 버튼을 눌러 아래쪽에 목록·상세가 새로 열리면 그 자리로 화면을 옮긴다(근무 집계 '날짜 보기', 역할 '사번 보기' 등).
 * key 가 비어 있지 않은 값으로 바뀔 때마다 ref 를 단 요소가 화면 위쪽(scroll-margin-top 만큼 아래)에 오도록 스크롤한다.
 *
 * scrollIntoView 는 쓰지 않는다(2026-12-27): Safari 에서 부드러운 scrollIntoView 뒤 화면과 클릭 위치가 어긋나
 * 커서보다 한참 아래가 눌리는 문제가 있었다. 스크롤되는 상자(문서 또는 가장 가까운 스크롤 조상)에 scrollTo 를 직접 부른다.
 * 움직임 줄이기 설정이면 부드럽게 넘기지 않고 바로 옮긴다. jsdom 에서는 아무것도 안 한다.
 */
export function useRevealScroll<T extends HTMLElement = HTMLDivElement>(key: unknown) {
  const ref = useRef<T>(null);
  useEffect(() => {
    if (key === null || key === undefined || key === '' || key === false) return;
    const id = requestAnimationFrame(() => {
      const el = ref.current;
      // jsdom 은 scrollTo 를 구현하지 않고 경고만 남긴다
      if (!el || /jsdom/i.test(navigator.userAgent)) return;
      const reduce = typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      const behavior: ScrollBehavior = reduce ? 'auto' : 'smooth';
      const margin = parseFloat(getComputedStyle(el).scrollMarginTop) || 0;
      const box = scrollParent(el);
      if (box) {
        if (typeof box.scrollTo !== 'function') return;
        const top = el.getBoundingClientRect().top - box.getBoundingClientRect().top + box.scrollTop - margin;
        box.scrollTo({ top: Math.max(0, top), behavior });
      } else {
        if (typeof window.scrollTo !== 'function') return;
        const top = el.getBoundingClientRect().top + window.scrollY - margin;
        window.scrollTo({ top: Math.max(0, top), behavior });
      }
    });
    return () => cancelAnimationFrame(id);
  }, [key]);
  return ref;
}
