// 메뉴·화면 권한·역할 변경 기록 탭 (#252)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { changesPath, createMockMenuApi, httpMenuApi, type ChangePage, type ChangeQuery, type MenuApi } from '../api/menus';
import { createMockTenantRoleApi } from '../api/tenantRoles';
import { MenuChangeLogPanel, summarize, summarizeOrder } from './MenuChangeLogPanel';
import { MenuManager } from './MenusPage';
import { TenantRoleManager } from './TenantRolesPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

const PAGE: ChangePage = {
  total: 51, page: 0, size: 50,
  items: [
    { logId: 2, changedAt: '2026-02-28T09:05:00', actorEnterCd: 'C001', actorLoginId: 'admin', targetKind: 'MENU_GROUP',
      targetKey: '7', before: { name: '인사' }, after: { name: '인사관리' } },
    { logId: 1, changedAt: '2026-02-27T18:00:00', actorEnterCd: 'C001', actorLoginId: 'admin', targetKind: 'ROLE_SCREEN',
      targetKey: 'HR', before: null, after: ['hr:VIEW', 'hr:WRITE'] },
  ],
};

describe('변경 기록 API', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('빈 조건은 보내지 않고 법인도 보내지 않는다', async () => {
    expect(changesPath({ from: '', to: '', kind: '', page: 0 })).toBe('/admin/menus/changes?page=0');
    expect(changesPath({ from: '2026-02-01', to: '2026-02-29', kind: 'ROLE', page: 2 }))
      .toBe('/admin/menus/changes?from=2026-02-01&to=2026-02-29&kind=ROLE&page=2');
    const fetchMock = vi.fn(async () => new Response(JSON.stringify(PAGE), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpMenuApi.changes({ from: '', to: '', kind: 'MENU_ITEM', page: 0 });
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls[0][0]).toBe('/api/admin/menus/changes?kind=MENU_ITEM&page=0');
  });

  it('전후 요약: 없음은 -, 객체는 이름: 값, 배열은 쉼표', () => {
    expect(summarize(null)).toBe('-');
    expect(summarize({ label: null, hidden: true })).toBe('label: 기본 · hidden: true');
    expect(summarize(['hr:VIEW', 'hr:WRITE'])).toBe('hr:VIEW, hr:WRITE');
    expect(summarize([])).toBe('(없음)');
  });

  it('메뉴 순서 기록은 달라진 구간만 화면 이름으로 보여 준다', () => {
    const name = (id: number) => ({ 1: '홈', 2: '인사관리' })[id] ?? `대메뉴 ${id}`;
    const before = [{ groupId: 1, screenIds: ['home'] }, { groupId: 2, screenIds: ['people', 'org', 'appointments', 'retirements'] }];
    expect(summarizeOrder(before, [before[0], { groupId: 2, screenIds: ['people', 'appointments', 'org', 'retirements'] }], name))
      .toEqual(['인사관리: 조직도 › 인사발령', '인사관리: 인사발령 › 조직도']);
    // 다른 대메뉴로 옮기고 대메뉴 순서도 바꿈
    expect(summarizeOrder(before, [{ groupId: 2, screenIds: ['people', 'appointments', 'retirements'] }, { groupId: 1, screenIds: ['home', 'org'] }], name))
      .toEqual(['대메뉴: 홈 › 인사관리 / 인사관리: 조직도 / 홈: (없음)', '대메뉴: 인사관리 › 홈 / 인사관리: (없음) / 홈: 조직도']);
    expect(summarizeOrder(before, before, name)).toEqual(['바뀐 순서 없음', '바뀐 순서 없음']);
    expect(summarizeOrder(null, before, name)).toBeNull();
  });
});

describe('MenuChangeLogPanel', () => {
  let host: HTMLDivElement;
  let root: Root;
  let calls: ChangeQuery[];
  let api: MenuApi;
  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    calls = [];
    api = { ...createMockMenuApi(), changes: async (q) => { calls.push(q); return { ...PAGE, page: q.page }; } };
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  const buttonText = (text: string) => [...document.querySelectorAll<HTMLButtonElement>('button')].find((b) => b.textContent?.trim().startsWith(text))!;
  const setValue = (el: HTMLInputElement | HTMLSelectElement, value: string) => {
    const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
  };

  it('누가·언제·무엇을·전후를 보여 주고 조건·쪽을 바꿔 다시 부른다', async () => {
    act(() => root.render(<MenuChangeLogPanel api={api} />));
    await flush();
    const text = document.body.textContent ?? '';
    expect(text).toContain('2026-02-28 09:05:00');
    expect(text).toContain('admin');
    expect(text).toContain('대메뉴');
    expect(text).toContain('name: 인사관리');
    expect(text).toContain('hr:VIEW, hr:WRITE');
    expect(text).toContain('51건');

    expect(document.querySelector('input[type="date"]')).toBeNull();   // 브라우저 기본 날짜 입력 대신 DateField(#264)
    const [from, to] = [...document.querySelectorAll<HTMLInputElement>('input.picker__input')];
    act(() => { setValue(from, '2026-02-01'); setValue(to, '2026-02-28'); setValue(document.querySelector('select')!, 'ROLE_SCREEN'); });
    act(() => buttonText('조회').click());
    await flush();
    expect(calls.at(-1)).toEqual({ from: '2026-02-01', to: '2026-02-28', kind: 'ROLE_SCREEN', page: 0 });

    act(() => buttonText('다음').click());
    await flush();
    expect(calls.at(-1)?.page).toBe(1);
    expect(buttonText('다음').disabled).toBe(true);
  });

  it('처음부터 잘못된 날짜를 입력하면 빈 조건으로 조회하지 않는다', async () => {
    act(() => root.render(<MenuChangeLogPanel api={api} />));
    await flush();
    const n = calls.length;
    act(() => setValue(host.querySelector<HTMLInputElement>('input.picker__input')!, '2026-13-01'));
    act(() => buttonText('조회').click());
    await flush();
    expect(calls).toHaveLength(n);
  });

  it('시작이 끝보다 늦으면 부르지 않고 알린다, 서버 오류도 보여 준다', async () => {
    act(() => root.render(<MenuChangeLogPanel api={api} />));
    await flush();
    const n = calls.length;
    const [from, to] = [...document.querySelectorAll<HTMLInputElement>('input.picker__input')];
    act(() => { setValue(from, '2026-03-02'); setValue(to, '2026-03-01'); });
    act(() => buttonText('조회').click());
    await flush();
    expect(calls.length).toBe(n);
    expect(document.querySelector('[role="alert"]')?.textContent).toContain('시작 날짜가 끝 날짜보다 늦어요');

    act(() => root.render(<MenuChangeLogPanel api={{ ...api, changes: async () => { throw new Error('권한이 없어요'); } }} />));
    await flush();
    expect(document.body.textContent).toContain('권한이 없어요');
  });

  it('메뉴 관리와 역할·권한 화면에 변경 기록 탭이 있다', async () => {
    act(() => root.render(<MenuManager api={api} toast={vi.fn()} />));
    await flush();
    act(() => buttonText('변경 기록').click());
    await flush();
    expect(document.body.textContent).toContain('name: 인사관리');

    act(() => root.render(<TenantRoleManager api={createMockTenantRoleApi()} toast={vi.fn()} changeApi={api} />));
    await flush();
    act(() => buttonText('변경 기록').click());
    await flush();
    expect(document.body.textContent).toContain('hr:VIEW, hr:WRITE');
  });
});
