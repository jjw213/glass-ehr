import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createMockEmployeeSearchApi } from '../api/employeeSearch';
import type { FormField } from '../api/forms';
import type { EmployeeSummary } from '../api/org';
import { EmployeePicker } from './EmployeePicker';
import { FormFieldsInput } from './FormFields';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const fake = (i: number, deptId: number): EmployeeSummary => ({
  empId: i, empNo: `F${String(i).padStart(4, '0')}`, name: `가짜사원${i}`, currentDeptId: deptId, jobGradeCode: null,
  jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2020-01-01', retireDate: null,
});
// 가짜 사원 1,000명: 홀수는 부서 10, 짝수는 부서 20.
const MANY = Array.from({ length: 1000 }, (_, i) => fake(i + 1, (i + 1) % 2 ? 10 : 20));
const NAMES = { 10: '가짜1팀', 20: '가짜2팀' };

describe('EmployeePicker', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const type = (el: HTMLInputElement, value: string) => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  };
  const wait = () => act(async () => { await new Promise((r) => setTimeout(r, 300)); });
  const rows = () => [...host.querySelectorAll('.emp-picker__row')].map((l) => l.textContent);

  it('많이 고르면 이름표를 "외 N명"으로 접고, 펼쳐서 뺄 수 있다', async () => {
    let latest: number[] = [];
    function Host() {
      const [v, setV] = useState(MANY.slice(0, 12).map((e) => e.empId));
      return <EmployeePicker label="대상" value={v} onChange={(n) => { latest = n; setV(n); }} api={createMockEmployeeSearchApi(MANY, NAMES)} />;
    }
    await act(async () => { root.render(<Host />); });
    await wait();
    expect(host.querySelectorAll('.emp-chip')).toHaveLength(8);
    expect(host.textContent).toContain('가짜사원1(F0001)');
    const more = [...host.querySelectorAll('button')].find((b) => b.textContent === '외 4명')!;
    expect(more.getAttribute('aria-expanded')).toBe('false');
    await act(async () => { more.click(); });
    expect(host.querySelectorAll('.emp-chip')).toHaveLength(12);
    await act(async () => { host.querySelector<HTMLButtonElement>('[aria-label="대상에서 가짜사원12(F0012) 빼기"]')!.click(); });
    expect(latest).toHaveLength(11);
  });

  it('부서 범위 밖 사원은 검색에도 이름표에도 보이지 않는다', async () => {
    // 서버(EmployeeSearchController)가 부서장 관할 밖을 거른 결과를 흉내 낸다.
    const api = createMockEmployeeSearchApi(MANY, NAMES, (e) => e.currentDeptId === 10);
    await act(async () => { root.render(<EmployeePicker label="대상" value={[2]} onChange={() => {}} api={api} />); });
    await wait();
    expect(host.textContent).toContain('사원 2');
    expect(host.textContent).not.toContain('가짜사원2(');
    const input = host.querySelector<HTMLInputElement>('[aria-label="대상 사원 찾기"]')!;
    await act(async () => { input.focus(); type(input, '가짜2팀'); });
    await wait();
    expect(rows()).toEqual([]);
    expect(host.textContent).toContain('찾는 사원이 없어요');
  });

  it('폼 안의 검색 칸에서 Enter 를 눌러도 폼을 제출하지 않고 검색만 한다', async () => {
    let submitted = 0;
    await act(async () => {
      root.render(
        <form onSubmit={(e) => { e.preventDefault(); submitted += 1; }}>
          <EmployeePicker label="대상" value={[1]} onChange={() => {}} api={createMockEmployeeSearchApi(MANY, NAMES)} />
          <button type="submit">저장</button>
        </form>,
      );
    });
    const input = host.querySelector<HTMLInputElement>('[aria-label="대상 사원 찾기"]')!;
    await act(async () => { input.focus(); type(input, '가짜사원778'); });
    let ev!: KeyboardEvent;
    await act(async () => {
      ev = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true });
      input.dispatchEvent(ev);
    });
    expect(ev.defaultPrevented).toBe(true);
    await wait();
    expect(submitted).toBe(0);
    expect(rows()).toEqual(['가짜사원778(F0778)가짜2팀']);
  });

  it('신청서 사원 칸은 이름으로 골라 사원 ID 숫자 하나로 저장한다', async () => {
    const fields: FormField[] = [{ key: 'proxy', label: '업무 대행자', type: 'EMPLOYEE', required: true } as FormField];
    let values: Record<string, unknown> = {};
    function Host() {
      const [v, setV] = useState<Record<string, unknown>>({});
      return <FormFieldsInput fields={fields} values={v} onChange={(n) => { values = n; setV(n); }} employeeSearchApi={createMockEmployeeSearchApi(MANY, NAMES)} />;
    }
    await act(async () => { root.render(<Host />); });
    const input = host.querySelector<HTMLInputElement>('[aria-label="업무 대행자 사원 찾기"]')!;
    expect(input.required).toBe(true);
    await act(async () => { input.focus(); type(input, '가짜사원777'); });
    await wait();
    expect(rows()).toEqual(['가짜사원777(F0777)가짜1팀']);
    const radio = host.querySelector<HTMLInputElement>('.emp-picker__row input')!;
    expect(radio.type).toBe('radio');
    await act(async () => { radio.click(); });
    expect(values.proxy).toBe(777);
    expect(host.querySelector('.emp-picker__box')).toBeNull();
    expect(host.textContent).toContain('가짜사원777(F0777)');
    await act(async () => { host.querySelector<HTMLButtonElement>('[aria-label="업무 대행자에서 가짜사원777(F0777) 빼기"]')!.click(); });
    expect(values.proxy).toBe('');
  });
});
