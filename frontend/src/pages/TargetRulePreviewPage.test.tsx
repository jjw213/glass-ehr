// 시스템관리 > 대상자 조건 미리보기 (#213)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockCodeApi } from '../api/codes';
import { createMockOrgApi } from '../api/org';
import type { TargetPreview, TargetRuleApi } from '../api/targetRules';
import { canPreviewTargets, navGroupsFor } from '../nav';
import { TargetRulePreview } from './TargetRulePreviewPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function setDate(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('대상자 조건 미리보기 메뉴·권한', () => {
  it('미리보기 API 와 같은 권한(EMP_READ_ALL·EMP_WRITE·CODE_WRITE 중 하나)', () => {
    expect(canPreviewTargets(['EMP_READ_ALL'])).toBe(true);
    expect(canPreviewTargets(['EMP_WRITE'])).toBe(true);
    expect(canPreviewTargets(['CODE_WRITE'])).toBe(true);
    expect(canPreviewTargets(['PRIVACY_LOG_READ'])).toBe(false);
  });

  it('사원 관리(EMP_WRITE) 권한이 있으면 시스템관리 아래에 보이고, 없으면 안 보인다', () => {
    const items = (role: 'HR' | 'ADMIN' | 'EMPLOYEE', perms: string[]) =>
      navGroupsFor(role, perms).find((g) => g.module.id === 'system')?.items.map((n) => n.id) ?? [];
    expect(items('HR', ['EMP_WRITE'])).toContain('targetRules');
    expect(items('ADMIN', ['EMP_WRITE'])).toContain('targetRules');
    expect(items('HR', [])).not.toContain('targetRules');
    expect(items('EMPLOYEE', [])).not.toContain('targetRules');
  });
});

describe('TargetRulePreview 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('조건을 만들고 고른 기준일로 미리보기를 부른다(저장 없음), 모두 지우기로 처음 상태', async () => {
    const preview = vi.fn(async (_rule, date: string): Promise<TargetPreview> => ({ date, count: 3, page: 0, size: 50, items: null }));
    const api: TargetRuleApi = { preview };
    act(() => root.render(<TargetRulePreview api={api} orgApi={createMockOrgApi()} codeApi={createMockCodeApi()} today="2026-12-01" />));
    await flush();

    const buttons = () => Array.from(host.querySelectorAll('button'));
    const byText = (t: string) => buttons().find((b) => b.textContent?.includes(t))!;
    expect(byText('모두 지우기').disabled).toBe(true);

    const date = host.querySelector<HTMLInputElement>('input[type="date"]')!;
    expect(date.value).toBe('2026-12-01');
    act(() => setDate(date, '2026-06-30'));
    act(() => byText('2026-06-30 기준 대상자 미리보기').click());
    await flush();
    expect(preview).toHaveBeenCalledTimes(1);
    expect(preview.mock.calls[0][1]).toBe('2026-06-30');
    expect(host.textContent).toContain('3명');
    expect(host.textContent).toContain('명단은 전체 사원 조회 권한이 있을 때만');

    act(() => byText('조건 묶음 추가').click());
    await flush();
    expect(host.querySelectorAll('fieldset.target-group')).toHaveLength(1);
    expect(host.textContent).not.toContain('3명'); // 조건이 바뀌면 이전 결과는 지운다
    expect(byText('모두 지우기').disabled).toBe(false);

    act(() => byText('모두 지우기').click());
    await flush();
    expect(host.querySelectorAll('fieldset.target-group')).toHaveLength(0);
    expect(byText('모두 지우기').disabled).toBe(true);
  });
});
