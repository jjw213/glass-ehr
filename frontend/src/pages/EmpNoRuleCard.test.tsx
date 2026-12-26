import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockEmpNoRuleApi, empNoRuleProblems, empNoSample } from '../api/empNoRule';
import { EmpNoRuleCard } from './EmpNoRuleCard';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (root: ParentNode, text: string) =>
  [...root.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;
function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('사번 규칙 검사(백엔드 EmpNoRule.problems 와 같음)', () => {
  it('토큰과 영문·숫자·. _ - 만, 순번 한 번, 20자 이하', () => {
    expect(empNoRuleProblems('{SITE}-{YYYY}-{SEQ}', 3)).toEqual([]);
    expect(empNoRuleProblems('{YYYY}{SEQ}', 3)).toEqual([]);
    expect(empNoRuleProblems('{YYYY}', 3)[0]).toContain('{SEQ}');
    expect(empNoRuleProblems('A/{SEQ}', 3)[0]).toContain("'/'");
    expect(empNoRuleProblems('-{SEQ}', 3)[0]).toContain('영문이나 숫자로 시작');
    expect(empNoRuleProblems('ABCDEFGHIJKLMN{YYYY}{SEQ}', 3)[0]).toContain('20자');
    expect(empNoSample('{YYYY}{SEQ}', 3, 2025)).toBe('2025001');
    expect(empNoSample('E{YY}-{SEQ}', 4, 2026)).toBe('E26-0001');
  });
});

describe('사번 규칙 카드', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('기본 형식을 보여 주고, 연도+순번을 골라 저장하고, 기본값으로 되돌린다', async () => {
    const api = createMockEmpNoRuleApi();
    const toast = vi.fn();
    await act(async () => { root.render(<EmpNoRuleCard api={api} toast={toast} />); });
    await flush();
    expect(host.querySelector('[aria-label="지금 사번 규칙"]')!.textContent).toContain('S01-2026-001');
    expect(host.textContent).toContain('기본값');
    await act(async () => { button(host, '연도+순번')!.click(); });
    expect(host.querySelector('[aria-label="예시 사번"]')!.textContent).toMatch(/\d{4}001/);
    await act(async () => { button(host, '저장')!.click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('사번 규칙을 저장했어요. 다음 등록부터 2026001 처럼 매겨요');
    expect(host.textContent).toContain('회사가 정함');
    await act(async () => { button(host, '기본값으로')!.click(); });
    await flush();
    expect((await api.get()).custom).toBe(false);
  });

  it('형식이 잘못되면 문제를 보여 주고 저장을 막는다', async () => {
    await act(async () => { root.render(<EmpNoRuleCard api={createMockEmpNoRuleApi()} toast={vi.fn()} />); });
    await flush();
    await act(async () => { type(host.querySelector<HTMLInputElement>('label.field input')!, 'A/{SEQ}'); });
    expect(host.querySelector('[aria-label="형식 문제"]')!.textContent).toContain("'/'");
    expect(button(host, '저장')!.disabled).toBe(true);
  });
});
