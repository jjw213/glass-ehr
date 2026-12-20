// 메뉴 관리 화면과 서버 메뉴로 그리기 (#246)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockMenuApi, httpMenuApi, type AdminMenu, type MenuApi } from '../api/menus';
import { NAV, navGroupsFor, topPillsFor } from '../nav';
import { PAGE_IDS } from '../state/store';
import { MenuManager } from './MenusPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

const ADMIN_PERMS = ['ROLE_MANAGE', 'EMP_WRITE', 'CODE_WRITE'];
const ids = (groups: ReturnType<typeof navGroupsFor>) => groups.map((g) => `${g.module.label}:${g.items.map((n) => n.id).join(',')}`);

describe('메뉴 관리 메뉴', () => {
  it('서버 메뉴와 기본 배치 모두 화면 조회 권한을 적용하고 별도 기능 권한을 유지한다', async () => {
    const screens = { forms: ['VIEW', 'WRITE'], appointments: ['VIEW'], tenantRoles: ['VIEW'] };
    for (const menu of [await createMockMenuApi().my(), null]) {
      const visible = navGroupsFor('EMPLOYEE', [], undefined, menu, screens).flatMap((g) => g.items.map((n) => n.id));
      expect(visible).toEqual(['appointments', 'forms']);
      expect(navGroupsFor('ADMIN', ADMIN_PERMS, undefined, menu, {})).toEqual([]);
      expect(navGroupsFor('EMPLOYEE', [], ['hr'], menu, screens).flatMap((g) => g.items.map((n) => n.id))).toEqual(['appointments']);
    }
  });

  it('menus 화면은 nav.ts·주소 목록에 있고 ROLE_MANAGE 일 때만 시스템관리에 보인다', () => {
    expect(NAV.map((n) => n.id)).toContain('menus');
    expect(PAGE_IDS).toContain('menus');
    const sys = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'system')?.items.map((n) => n.id) ?? [];
    expect(sys(['ROLE_MANAGE'])).toContain('menus');
    expect(sys(['EMP_WRITE'])).not.toContain('menus');
  });

  it('서버 메뉴가 없으면(응답 전·실패) nav.ts 기본 배치, 상단 pill 은 지금과 같다', () => {
    expect(ids(navGroupsFor('HR', ADMIN_PERMS, undefined, null))).toEqual(ids(navGroupsFor('HR', ADMIN_PERMS)));
    expect(topPillsFor(navGroupsFor('EMPLOYEE', [])).map((n) => n.id)).toEqual(NAV.filter((n) => n.top).map((n) => n.id));
  });
});

describe('httpMenuApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('경로와 본문 — 법인은 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ groups: [] }), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpMenuApi.my();
    await httpMenuApi.addGroup('자주 쓰는 화면');
    await httpMenuApi.removeGroup(9);
    await httpMenuApi.updateItem('org', { label: '조직', shortLabel: null, hidden: true });
    await httpMenuApi.reorder([{ groupId: 1, screenIds: ['home'] }]);
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => [c[1].method ?? 'GET', c[0]])).toEqual([
      ['GET', '/api/menu'], ['POST', '/api/admin/menus/groups'], ['DELETE', '/api/admin/menus/groups/9'],
      ['PUT', '/api/admin/menus/items/org'], ['PUT', '/api/admin/menus/order'],
    ]);
    expect(JSON.parse(String(calls[3][1].body))).toEqual({ label: '조직', shortLabel: null, hidden: true });
  });
});

describe('MenuManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: MenuApi;
  const toast = vi.fn();
  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    api = createMockMenuApi(); toast.mockReset();
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  const q = <T extends Element = HTMLElement>(sel: string) => document.querySelector<T & HTMLElement>(sel);
  const byLabel = <T extends HTMLElement = HTMLButtonElement>(label: string) => q<T>(`[aria-label="${label}"]`);
  const buttonText = (text: string) => [...document.querySelectorAll<HTMLButtonElement>('button')].find((b) => b.textContent?.trim().startsWith(text))!;
  const setInput = (el: HTMLInputElement, value: string) => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  };
  const setSelect = (el: HTMLSelectElement, value: string) => {
    Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('change', { bubbles: true }));
  };
  const render = async (onSaved = vi.fn()) => {
    act(() => root.render(<MenuManager api={api} toast={toast} onSaved={onSaved} />));
    await flush();
    return onSaved;
  };
  const saveWithConfirm = async () => {
    act(() => buttonText('저장').click());
    expect(document.body.textContent).toContain('메뉴를 저장할까요?');
    const dialogSave = [...document.querySelectorAll<HTMLButtonElement>('.modal button, [role="dialog"] button')].find((b) => b.textContent === '저장')!;
    await act(async () => { dialogSave.click(); });
    await flush();
  };

  it('필수 화면(홈·설정·역할·권한·메뉴 관리)에는 숨김 버튼이 없다', async () => {
    await render();
    for (const label of ['홈', '설정', '역할·권한', '메뉴 관리']) expect(byLabel(`${label} 보이기`)).toBeNull();
    expect(byLabel('조직도 보이기')).not.toBeNull();
  });

  it('숨김은 저장 확인 뒤 메뉴(PC·모바일 공통 navGroupsFor)에서 빠진다', async () => {
    const onSaved = await render();
    act(() => byLabel('조직도 보이기')!.click());
    // 저장 전에는 서버 메뉴가 그대로다
    expect((await api.my()).groups.flatMap((g) => g.items).map((i) => i.screenId)).toContain('org');
    // 미리보기 탭에서 빠진 것을 먼저 본다
    act(() => buttonText('미리보기').click());
    expect(q('[aria-label="인사관리 미리보기"]')!.textContent).not.toContain('조직도');
    await saveWithConfirm();
    expect(onSaved).toHaveBeenCalled();
    const menu = await api.my();
    expect(navGroupsFor('HR', ADMIN_PERMS, undefined, menu).flatMap((g) => g.items).map((n) => n.id)).not.toContain('org');
    expect(toast).toHaveBeenCalledWith(expect.stringContaining('메뉴를 저장했어요'));
  });

  it('화면 이동·순서·이름이 메뉴에 반영되고 상단 pill 은 대메뉴의 첫 화면이다', async () => {
    await render();
    // 다른 대메뉴로 옮기기(휴대폰·키보드용 고르기)
    const attendanceKey = [...byLabel<HTMLSelectElement>('조직도 대메뉴 옮기기')!.options].find((o) => o.textContent === '근태관리')!.value;
    act(() => setSelect(byLabel<HTMLSelectElement>('조직도 대메뉴 옮기기')!, attendanceKey));
    // 근태관리 끝으로 간 조직도를 맨 위로: 끌어 놓기
    const target = q('[data-screen="attendance"]')!;
    const dragged = q('[data-screen="org"]')!;
    act(() => { dragged.dispatchEvent(new Event('dragstart', { bubbles: true })); });
    act(() => { target.dispatchEvent(new Event('drop', { bubbles: true, cancelable: true })); });
    act(() => setInput(byLabel<HTMLInputElement>('조직도 이름')!, '조직 보기'));
    await saveWithConfirm();

    const groups = navGroupsFor('HR', ADMIN_PERMS, undefined, await api.my());
    const att = groups.find((g) => g.module.id === 'attendance')!;
    expect(att.items[0]).toMatchObject({ id: 'org', label: '조직 보기' });
    expect(groups.find((g) => g.module.id === 'hr')!.items.map((n) => n.id)).not.toContain('org');
    expect(topPillsFor(groups).map((n) => n.id)).toContain('org');
  });

  it('이름을 바꾼 대메뉴의 원래 이름으로 새 대메뉴를 추가한다', async () => {
    await render();
    const original = (await api.admin()).groups.find((g) => g.name === '인사관리')!;
    act(() => setInput(byLabel<HTMLInputElement>('인사관리 대메뉴 이름')!, '인사'));
    act(() => setInput(byLabel<HTMLInputElement>('새 대메뉴 이름')!, '인사관리'));
    act(() => buttonText('대메뉴 추가').click());
    await saveWithConfirm();
    const { groups } = await api.admin();
    expect(groups.find((g) => g.groupId === original.groupId)?.name).toBe('인사');
    expect(groups.some((g) => g.name === '인사관리' && g.groupId !== original.groupId)).toBe(true);
  });

  it('두 대메뉴의 이름을 교환해도 각 그룹의 화면은 유지된다', async () => {
    await render();
    const hr = byLabel<HTMLInputElement>('인사관리 대메뉴 이름')!;
    const attendance = byLabel<HTMLInputElement>('근태관리 대메뉴 이름')!;
    act(() => setInput(hr, '근태관리'));
    act(() => setInput(attendance, '인사관리'));
    await saveWithConfirm();
    const { groups } = await api.admin();
    expect(groups.find((g) => g.items.some((i) => i.screenId === 'org'))?.name).toBe('근태관리');
    expect(groups.find((g) => g.items.some((i) => i.screenId === 'attendance'))?.name).toBe('인사관리');
  });

  it('대메뉴 추가·이동 후 저장, 화면이 있는 대메뉴는 지울 수 없다', async () => {
    await render();
    expect(byLabel('메시지 대메뉴 삭제')!.disabled).toBe(true);
    act(() => setInput(byLabel<HTMLInputElement>('새 대메뉴 이름')!, '자주 쓰는 화면'));
    act(() => buttonText('대메뉴 추가').click());
    expect(byLabel('자주 쓰는 화면 대메뉴 삭제')!.disabled).toBe(false);
    const key = [...byLabel<HTMLSelectElement>('메시지 대메뉴 옮기기')!.options].find((o) => o.textContent === '자주 쓰는 화면')!.value;
    act(() => setSelect(byLabel<HTMLSelectElement>('메시지 대메뉴 옮기기')!, key));
    // 비어진 메시지 대메뉴는 이제 지울 수 있다
    act(() => byLabel('메시지 대메뉴 삭제')!.click());
    await saveWithConfirm();
    const admin = await api.admin();
    expect(admin.groups.map((g) => g.name)).not.toContain('메시지');
    expect(admin.groups.find((g) => g.name === '자주 쓰는 화면')!.items.map((i) => i.screenId)).toEqual(['messages']);
    const mine = navGroupsFor('EMPLOYEE', [], undefined, await api.my());
    expect(mine.find((g) => g.module.label === '자주 쓰는 화면')!.items.map((n) => n.id)).toEqual(['messages']);
  });

  it('구독하지 않은 기능의 화면은 회색으로 보이고 이동은 된다', async () => {
    const base = await api.admin();
    const off: AdminMenu = { groups: base.groups.map((g) => ({ ...g, items: g.items.map((i) => ({ ...i, moduleEnabled: i.module !== 'payroll' })) })) };
    api = { ...api, admin: async () => off };
    await render();
    const row = q('[data-screen="payroll"]')!;
    expect(row.classList.contains('menu-item--off')).toBe(true);
    expect(row.textContent).toContain('구독하지 않은 기능');
    expect(byLabel<HTMLSelectElement>('급여명세서 대메뉴 옮기기')!.disabled).toBe(false);
  });

  it('바꾼 것이 없으면 저장 버튼이 꺼져 있고, 되돌리기는 초안을 버린다', async () => {
    await render();
    expect(buttonText('저장').disabled).toBe(true);
    act(() => byLabel('조직도 보이기')!.click());
    expect(buttonText('저장').textContent).toContain('(1)');
    act(() => buttonText('되돌리기').click());
    expect(buttonText('저장').disabled).toBe(true);
  });
});
