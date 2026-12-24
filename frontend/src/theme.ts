/**
 * 화면 테마(#392)는 `.theme` 의 클래스·CSS 변수로만 바꾼다(global.css 1. tokens).
 * - 강조색: `--accent`, 그 위 글자·체크 표시 `--on-accent`(흰색·검정 중 대비가 큰 쪽)
 * - 유리 진하기: `glass-clear`·`glass-strong`(보통은 클래스 없음) → `--glass`·`--blur`
 * - 글자 크기: `font-large` → `--fs`(모든 font-size 에 곱한다)
 * 상태색(정상·주의·초과 등)은 뜻이 있으므로 여기서 바꾸지 않는다.
 */
import type { CSSProperties } from 'react';
import { onAccent, safeAccent, type Theme } from './api/display';

export function themeClass(night: boolean, t: Theme): string {
  return ['theme', night && 'night', t.glass !== 'normal' && `glass-${t.glass}`, t.fontSize === 'large' && 'font-large']
    .filter(Boolean).join(' ');
}

export function themeStyle(t: Theme): CSSProperties {
  const accent = safeAccent(t.accent);
  return { '--accent': accent, '--on-accent': onAccent(accent) } as CSSProperties;
}
