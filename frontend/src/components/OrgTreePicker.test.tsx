import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { flattenDepts, type DeptNode } from '../api/employees';
import { OrgTreePicker } from './OrgTreePicker';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const node = (deptId: number, deptCode: string, name: string, parentDeptId: number | null, children: DeptNode[] = []): DeptNode => ({
  deptId, deptCode, name, parentDeptId, headEmpId: null, sortOrder: deptId, validFrom: '2020-01-01', validTo: null, children,
});
const DEPTS = flattenDepts([
  node(1, 'A', '경영본부(예시)', null, [node(2, 'A1', '인사팀(예시)', 1), node(3, 'A2', '재무팀(예시)', 1)]),
  node(4, 'B', '개발본부(예시)', null, [node(5, 'B1', '개발1팀(예시)', 4, [node(6, 'B11', '모바일파트(예시)', 5)])]),
]);

describe('OrgTreePicker', () => {
  let host: HTMLDivElement;
  let root: Root;
  let latest: string[];
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  function Host({ initial }: { initial: string[] }) {
    const [v, setV] = useState(initial);
    return <OrgTreePicker label="조직" depts={DEPTS} values={v}
      onToggle={(x, on) => { const n = on ? [...v, x] : v.filter((y) => y !== x); latest = n; setV(n); }} />;
  }
  const names = () => [...host.querySelectorAll('.org-picker__node label')].map((l) => l.textContent);
  const type = (el: HTMLInputElement, value: string) => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  };

  it('처음엔 맨 위와 고른 조직의 상위만 펼치고, 버튼으로 접고 편다', async () => {
    await act(async () => { root.render(<Host initial={['B1']} />); });
    expect(names()).toEqual(['경영본부(예시)', '개발본부(예시)', '개발1팀(예시)']);
    const twist = host.querySelector<HTMLButtonElement>('[aria-label="경영본부(예시) 펼치기"]')!;
    expect(twist.getAttribute('aria-expanded')).toBe('false');
    await act(async () => { twist.click(); });
    expect(names()).toContain('인사팀(예시)');
    await act(async () => { host.querySelector<HTMLButtonElement>('[aria-label="개발본부(예시) 접기"]')!.click(); });
    expect(names()).not.toContain('개발1팀(예시)');
  });

  it('검색하면 맞는 조직과 그 상위만 보이고, 체크로 고른다', async () => {
    await act(async () => { root.render(<Host initial={[]} />); });
    await act(async () => { type(host.querySelector<HTMLInputElement>('[aria-label="조직 찾기"]')!, '모바일'); });
    expect(names()).toEqual(['개발본부(예시)', '개발1팀(예시)', '모바일파트(예시)']);
    const box = [...host.querySelectorAll('.org-picker__node label')].find((l) => l.textContent === '모바일파트(예시)')!.querySelector('input')!;
    await act(async () => { box.click(); });
    expect(latest).toEqual(['B11']);
    await act(async () => { type(host.querySelector<HTMLInputElement>('[aria-label="조직 찾기"]')!, '없는조직'); });
    expect(host.textContent).toContain('찾는 조직이 없어요');
  });
});
