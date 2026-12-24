import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockCodeApi } from '../api/codes';
import { createMockEmployeeSearchApi, type EmployeeSearchApi } from '../api/employeeSearch';
import { createMockOrgApi, type OrgApi } from '../api/org';
import { EMPTY_TARGET_RULE, type TargetPreview, type TargetRule, type TargetRuleApi } from '../api/targetRules';
import { TargetRuleEditor } from './TargetRuleEditor';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function select(el: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('change', { bubbles: true }));
}
function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

const DATE = '2026-12-01';

describe('TargetRuleEditor', () => {
  let host: HTMLDivElement;
  let root: Root;
  let latest: TargetRule;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(
    initial: TargetRule = EMPTY_TARGET_RULE, preview?: TargetRuleApi['preview'], orgApi: OrgApi = createMockOrgApi(),
    searchApi: EmployeeSearchApi = createMockEmployeeSearchApi(),
  ) {
    const api: TargetRuleApi = {
      sites: async () => [{ code: 'S01', name: '본사(예시)' }, { code: 'S02', name: '지사(예시)' }],
      preview: vi.fn(preview ?? (async (_rule, date): Promise<TargetPreview> => ({
        date, count: 2, page: 0, size: 50,
        items: [{ empId: 1, empNo: 'E001', name: '예시사원01', deptId: 1, deptName: '대표이사실(예시)' }, { empId: 2, empNo: 'E002', name: '예시사원02', deptId: null, deptName: null }],
      }))),
    };
    const codeApi = createMockCodeApi();
    latest = initial;
    function Host() {
      const [v, setV] = useState(initial);
      return <TargetRuleEditor value={v} onChange={(n) => { latest = n; setV(n); }} date={DATE} api={api} orgApi={orgApi} codeApi={codeApi} searchApi={searchApi} />;
    }
    await act(async () => { root.render(<Host />); });
    await flush();
    await flush();
    return api;
  }

  const button = (text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(text) || b.getAttribute('aria-label') === text)!;
  const click = async (el: HTMLElement) => { await act(async () => { el.click(); }); await flush(); };
  const labelled = <T extends HTMLElement>(text: string) => {
    const l = [...host.querySelectorAll('label')].find((x) => x.textContent === text)!;
    return document.getElementById(l.htmlFor) as T;
  };
  const checkbox = (text: string) =>
    [...host.querySelectorAll('label.check')].find((l) => l.textContent?.includes(text))!.querySelector('input')!;

  it('조건이 없으면 전체 재직자 안내를 보이고, 묶음 추가 시 새 조건 항목에 초점을 둔다', async () => {
    await mount();
    expect(host.textContent).toContain('법인 전체 재직자');
    await click(button('조건 묶음 추가'));
    expect(latest.groups).toEqual([{ rules: [{ field: 'EMPLOYMENT_TYPE', op: 'IN', values: [] }] }]);
    expect(document.activeElement).toBe(labelled('묶음 1 조건 1 항목'));
  });

  it('묶음 안 조건(AND)과 또는 묶음(OR)을 만들어 설계 1.4 저장 형식으로 돌려준다', async () => {
    await mount();
    await click(button('조건 묶음 추가'));
    await act(async () => { checkbox('정규직').click(); });
    await click(button('그리고 조건 추가'));
    await act(async () => { select(labelled<HTMLSelectElement>('묶음 1 조건 2 항목'), 'TENURE'); });
    await act(async () => { type(labelled<HTMLInputElement>('묶음 1 조건 2 재직기간'), '3'); });
    await act(async () => { select(labelled<HTMLSelectElement>('묶음 1 조건 2 단위'), 'MONTH'); });
    await click(button('또는 조건 묶음 추가'));
    expect(document.activeElement).toBe(labelled('묶음 2 조건 1 항목'));
    await act(async () => { select(labelled<HTMLSelectElement>('묶음 2 조건 1 항목'), 'DEPT'); });
    await flush();
    await act(async () => { checkbox('개발본부(예시)').click(); });
    expect(latest).toEqual({
      version: 1,
      groups: [
        { rules: [{ field: 'EMPLOYMENT_TYPE', op: 'IN', values: ['REGULAR'] }, { field: 'TENURE', op: 'GTE', value: 3, unit: 'MONTH' }] },
        { rules: [{ field: 'DEPT', op: 'IN', values: ['DEMO_DEV'], includeChildren: true }] },
      ],
      include: [], exclude: [],
    });
  });

  it('조건을 지우면 앞 조건으로, 마지막 묶음을 지우면 묶음 추가 버튼으로 초점이 간다', async () => {
    await mount({ version: 1, groups: [{ rules: [{ field: 'EMP_STATUS', op: 'IN', values: ['ACTIVE'] }, { field: 'SITE', op: 'IN', values: ['S01'] }] }], include: [], exclude: [] });
    await click(button('묶음 1 조건 2 지우기'));
    expect(latest.groups[0].rules).toHaveLength(1);
    expect(document.activeElement).toBe(labelled('묶음 1 조건 1 항목'));
    await click(button('묶음 1 조건 1 지우기'));
    expect(latest.groups).toEqual([]);
    expect(document.activeElement).toBe(button('조건 묶음 추가'));
  });

  it('사업장은 목록에서 고르고, 목록에 없는 기존 코드도 뺄 수 있다', async () => {
    await mount({ version: 1, groups: [{ rules: [{ field: 'SITE', op: 'IN', values: ['S99'] }] }], include: [], exclude: [] });
    await act(async () => { checkbox('본사(예시) (S01)').click(); });
    expect(latest.groups[0].rules[0].values).toEqual(['S99', 'S01']);
    await act(async () => { checkbox('S99 (목록에 없음)').click(); });
    expect(latest.groups[0].rules[0].values).toEqual(['S01']);
  });

  /** 사원 선택 부품의 검색 칸을 열고(초점) 검색어를 넣은 뒤 결과가 올 때까지 기다린다. */
  const search = async (title: string, q = '') => {
    const input = host.querySelector<HTMLInputElement>(`[aria-label="${title} 사원 찾기"]`)!;
    await act(async () => { input.focus(); });
    if (q) await act(async () => { type(input, q); });
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });
    await flush();
  };
  const resultBox = (title: string) => host.querySelector<HTMLElement>(`[aria-label="${title} 검색 결과"]`)!;
  const pickIn = (title: string, text: string) =>
    [...resultBox(title).querySelectorAll('label')].find((l) => l.textContent?.includes(text))!.querySelector('input')!;

  it('개별 포함·제외는 한쪽에만 들어간다', async () => {
    await mount();
    await search('항상 포함');
    await act(async () => { pickIn('항상 포함', 'S01-2018-001').click(); });
    expect(latest.include).toEqual([1]);
    await search('항상 제외');
    await act(async () => { pickIn('항상 제외', 'S01-2018-001').click(); });
    expect(latest).toMatchObject({ include: [], exclude: [1] });
    await click(host.querySelector<HTMLButtonElement>('button[aria-label^="항상 제외에서 "][aria-label$="(S01-2018-001) 빼기"]')!);
    expect(latest.exclude).toEqual([]);
  });

  it('개별 포함·제외 사원 검색에는 기준일 전에 퇴직한 사원도 보인다', async () => {
    const searchApi = createMockEmployeeSearchApi([{
      empId: 99, empNo: 'E099', name: '예시퇴직자', currentDeptId: null, jobGradeCode: null,
      jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2020-01-01', retireDate: '2025-12-31',
    }], {});
    await mount(EMPTY_TARGET_RULE, undefined, createMockOrgApi(), searchApi);
    await search('항상 포함');
    await search('항상 제외');
    expect(resultBox('항상 포함').textContent).toContain('예시퇴직자(E099)');
    expect(resultBox('항상 제외').textContent).toContain('예시퇴직자(E099)');
    expect(searchApi.calls.every((c) => c.includeRetired === true && c.hiredBy === DATE)).toBe(true);
  });

  it('사원이 많으면 이름·사번으로 찾아 고르고, 긴 미리보기 명단은 상자 안에서 찾고 더 볼 수 있다', async () => {
    const many = Array.from({ length: 1000 }, (_, i) => ({
      empId: i + 1, empNo: `E${String(i + 1).padStart(4, '0')}`, name: `가짜사원${i + 1}`, currentDeptId: null, jobGradeCode: null,
      jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2020-01-01', retireDate: null,
    }));
    const preview = vi.fn(async (_r: TargetRule, date: string, page = 0, size = 50, q = ''): Promise<TargetPreview> => {
      const hits = many.filter((e) => !q || e.name.includes(q) || e.empNo.toLowerCase().includes(q.toLowerCase()));
      return {
        date, count: many.length, matched: hits.length, page, size,
        items: hits.slice(page * size, page * size + size).map((e) => ({ empId: e.empId, empNo: e.empNo, name: e.name, deptId: null, deptName: null })),
      };
    });
    await mount(EMPTY_TARGET_RULE, preview, createMockOrgApi(), createMockEmployeeSearchApi(many, {}));
    await search('항상 포함');
    // 1,000명이어도 결과 상자에는 50명만 그리고, 상자는 높이 고정(.list-box)이다.
    expect(resultBox('항상 포함').classList.contains('list-box')).toBe(true);
    expect(resultBox('항상 포함').querySelectorAll('input')).toHaveLength(50);
    await click(button('더 보기 (950명 남음)'));
    expect(resultBox('항상 포함').querySelectorAll('input')).toHaveLength(100);
    await search('항상 포함', 'e0037');
    expect([...resultBox('항상 포함').querySelectorAll('label')].map((l) => l.textContent)).toEqual(['가짜사원37(E0037)']);
    await act(async () => { pickIn('항상 포함', 'E0037').click(); });
    expect(latest.include).toEqual([37]);

    await click(button('기준 대상자 미리보기'));
    expect(host.querySelectorAll('.target-preview__list.list-box li')).toHaveLength(50);
    await click(button('더 보기 (50/1,000명)'));
    expect(host.querySelectorAll('.target-preview__list li')).toHaveLength(100);
    expect(preview).toHaveBeenLastCalledWith(latest, DATE, 1, 50, '');
    const find = host.querySelector<HTMLInputElement>('[aria-label="대상자 명단 찾기"]')!;
    // 검색어를 입력만 하고 찾기 전에 더 보기를 누르면, 지금 명단에 적용된 검색어(없음)로 이어 받는다.
    await act(async () => { type(find, 'E0999'); });
    await click(button('더 보기 (100/1,000명)'));
    expect(preview).toHaveBeenLastCalledWith(latest, DATE, 2, 50, '');
    expect(host.querySelectorAll('.target-preview__list li')).toHaveLength(150);
    await click(button('찾기'));
    expect([...host.querySelectorAll('.target-preview__list li')].map((l) => l.textContent)).toEqual(['가짜사원999 · E0999']);
    expect(host.textContent).toContain('1,000명이 대상이에요');
  });

  it('사원 선택은 키보드만으로 고르고 뺄 수 있다', async () => {
    await mount();
    await search('항상 포함', '예시');
    const first = resultBox('항상 포함').querySelector<HTMLInputElement>('input')!;
    await act(async () => { first.focus(); first.click(); }); // Space 는 체크 칸 click 으로 처리된다
    expect(latest.include).toHaveLength(1);
    const remove = host.querySelector<HTMLButtonElement>('button[aria-label^="항상 포함에서 "]')!;
    expect(remove.tagName).toBe('BUTTON');
    await act(async () => { remove.focus(); remove.click(); });
    expect(latest.include).toEqual([]);
    const input = host.querySelector<HTMLInputElement>('[aria-label="항상 포함 사원 찾기"]')!;
    await act(async () => { input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); });
    expect(host.querySelector('[aria-label="항상 포함 검색 결과"]')).toBeNull();
  });

  it('미리보기는 기준일로 인원 수와 명단을 보이고, 형식 오류면 서버를 부르지 않는다', async () => {
    const api = await mount({ version: 1, groups: [{ rules: [{ field: 'JOB_GRADE', op: 'IN', values: [] }] }], include: [], exclude: [] });
    await click(button('기준 대상자 미리보기'));
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('직급 조건의 값을 하나 이상');
    expect(api.preview).not.toHaveBeenCalled();

    await click(button('묶음 1 조건 1 지우기'));
    await click(button('기준 대상자 미리보기'));
    expect(api.preview).toHaveBeenCalledWith(EMPTY_TARGET_RULE, DATE);
    expect(host.textContent).toContain('2명이 대상이에요');
    expect(host.textContent).toContain('예시사원01 · E001 · 대표이사실(예시)');
  });

  it('명단 권한이 없으면 인원만, 서버 오류는 알림으로 보인다', async () => {
    let fail = false;
    await mount(EMPTY_TARGET_RULE, async (_r, date) => {
      if (fail) throw new Error('없는 사원이에요');
      return { date, count: 7, page: 0, size: 50, items: null };
    });
    await click(button('기준 대상자 미리보기'));
    expect(host.textContent).toContain('7명이 대상이에요');
    expect(host.textContent).toContain('전체 사원 조회 권한');
    fail = true;
    await click(button('기준 대상자 미리보기'));
    expect(host.querySelector('[role="alert"]')!.textContent).toBe('없는 사원이에요');
  });

  it('조건 변경 전에 시작한 미리보기 응답은 표시하지 않는다', async () => {
    let resolvePreview!: (preview: TargetPreview) => void;
    await mount(EMPTY_TARGET_RULE, () => new Promise((resolve) => { resolvePreview = resolve; }));
    await click(button('기준 대상자 미리보기'));
    await click(button('조건 묶음 추가'));
    await act(async () => {
      resolvePreview({ date: DATE, count: 9, page: 0, size: 50, items: null });
    });
    await flush();
    expect(host.textContent).not.toContain('9명이 대상이에요');
  });

  it('키보드 접근성: 모든 조작은 기본 컨트롤이고 이름이 있다', async () => {
    await mount({
      version: 1,
      groups: [{ rules: [{ field: 'DEPT', op: 'IN', values: [], includeChildren: true }, { field: 'TENURE', op: 'LT', value: 1, unit: 'YEAR' }, { field: 'SITE', op: 'IN', values: [] }] }],
      include: [1], exclude: [],
    });
    const controls = [...host.querySelectorAll<HTMLElement>('button, select, input')];
    expect(host.querySelectorAll('[tabindex], [onclick], div[role="button"]')).toHaveLength(0);
    for (const el of controls) {
      expect(el.tabIndex).toBeGreaterThanOrEqual(0);
      const name = el.getAttribute('aria-label')
        ?? (el.id ? [...host.querySelectorAll('label')].find((l) => l.htmlFor === el.id)?.textContent : null)
        ?? el.closest('label')?.textContent
        ?? el.textContent;
      expect(name?.trim(), el.outerHTML).toBeTruthy();
    }
    expect([...host.querySelectorAll('fieldset > legend')].map((l) => l.textContent)).toContain('조건 묶음 1');
    expect(host.querySelector('[aria-live="polite"]')).not.toBeNull();
  });
});
