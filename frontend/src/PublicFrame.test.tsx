import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it } from 'vitest';
import App from './App';
import css from './styles/global.css?raw';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('로그인 전 공개 화면 틀', () => {
  it('무료체험 신청은 테마(밤 배경) 안의 유리 카드로 그린다', () => {
    window.history.pushState(null, '', '/trial');
    const host = document.createElement('div');
    document.body.appendChild(host);
    const root = createRoot(host);
    act(() => root.render(<App />));
    const frame = host.querySelector('.theme.night.public-frame');
    expect(frame).not.toBeNull();
    expect(frame!.querySelector('.scene')).not.toBeNull();
    const card = frame!.querySelector('main.ops-login.glass')!;
    expect(card.querySelector('form[aria-label="무료체험 신청"]')).not.toBeNull();
    expect(card.querySelector('label.check input[type="checkbox"]')).not.toBeNull();
    expect(card.querySelector('.form__actions button.btn--primary')?.textContent).toBe('무료체험 신청');
    act(() => root.unmount());
    host.remove();
    window.history.pushState(null, '', '/');
  });

  it('창·상세 위젯·메뉴가 열려 있으면 뒤 화면 스크롤을 막는다', () => {
    expect(css).toContain('html:has(.drawer), html:has(.modal), html:has(.sheet.open) { overflow: hidden; }');
    expect(css).toMatch(/\.drawer__panel \{[^}]*overscroll-behavior: contain;/);
    expect(css).toMatch(/\.sheet__list \{[^}]*overscroll-behavior: contain;/);
  });
});
