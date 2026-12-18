import { act, type ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it } from 'vitest';
import css from '../../styles/global.css?raw';
import { Actions, PageHead } from './index';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mount = (node: ReactNode) => {
  const host = document.createElement('div');
  const root = createRoot(host);
  act(() => root.render(node));
  return { host, unmount: () => act(() => root.unmount()) };
};

describe('Actions 동작 버튼 묶음 (#336)', () => {
  it('주요 버튼은 다른 버튼 뒤(맨 오른쪽)에 그린다', () => {
    const { host, unmount } = mount(
      <Actions label="목록 동작" primary={<button>신규 등록</button>}>
        <button>새로 고침</button>
        <button>목록 내려받기</button>
      </Actions>,
    );
    const group = host.querySelector('[role="group"]')!;
    expect(group.getAttribute('aria-label')).toBe('목록 동작');
    expect([...group.querySelectorAll('button')].map((b) => b.textContent)).toEqual(['새로 고침', '목록 내려받기', '신규 등록']);
    expect(group.className).toBe('btn-row actions');
    unmount();
  });

  it('오른쪽 정렬 + 줄바꿈 시 각 줄을 오른쪽부터 채운다', () => {
    expect(css).toContain('.btn-row { display: flex; flex-wrap: wrap;');
    expect(css).toContain('.actions { justify-content: flex-end; margin-left: auto; max-width: 100%; }');
  });

  it('화면 머리(PageHead)의 오른쪽 버튼도 같은 묶음을 쓴다', () => {
    const { host, unmount } = mount(<PageHead title="인사정보" right={<button>신규 등록</button>} />);
    expect(host.querySelector('button')!.parentElement!.className).toBe('btn-row actions page-head__right');
    unmount();
  });

  it('폼 끝의 단독 동작 버튼도 오른쪽(입력칸 안 버튼은 왼쪽 유지)', () => {
    expect(css).toContain('.form > .btn:not(.btn--block) { align-self: flex-end; }');
    expect(css).toContain('.field > .btn:not(.btn--block) { align-self: flex-start; }');
  });

  it('휴대폰 폭에서 아래 줄로 내려간 카드 머리 버튼도 오른쪽 끝', () => {
    expect(css).toContain('.card-head > :not(:first-child) { max-width: 100%; margin-left: auto; }');
  });
});
