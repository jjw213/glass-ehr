// 역할·권한 화면 (#180)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockTenantRoleApi, httpTenantRoleApi, validateRoleName } from '../api/tenantRoles';
import { canManageRoles, navGroupsFor } from '../nav';
import { TenantRoleManager } from './TenantRolesPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const media = vi.hoisted(() => ({ mobile: false }));
vi.mock('../hooks/useMediaQuery', () => ({ useIsMobile: () => media.mobile }));

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('역할·권한 메뉴', () => {
  it('ROLE_MANAGE 권한(그룹 관리자)이 있을 때만 시스템관리 아래에 보인다', () => {
    expect(canManageRoles(['ROLE_MANAGE'])).toBe(true);
    expect(canManageRoles(['ENTER_COMPANY_MANAGE'])).toBe(false);
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'system')!.items.map((n) => n.id);
    expect(items(['ROLE_MANAGE'])).toContain('tenantRoles');
    expect(items(['EMP_WRITE'])).not.toContain('tenantRoles');
  });

  it('사용자 정의 역할도 서버 권한에 맞는 관리 메뉴를 볼 수 있다', () => {
    expect(navGroupsFor('EMPLOYEE', ['CODE_WRITE']).flatMap((g) => g.items).map((n) => n.id))
      .toEqual(expect.arrayContaining(['codes', 'attendanceCodes']));
    expect(navGroupsFor('EMPLOYEE', ['EMP_WRITE']).flatMap((g) => g.items).map((n) => n.id))
      .toEqual(expect.arrayContaining(['appointments', 'retirements', 'workPatterns']));
  });

  it('역할 이름은 1~50자', () => {
    expect(validateRoleName('근태 담당')).toBeNull();
    expect(validateRoleName('  ')).toContain('1~50자');
    expect(validateRoleName('가'.repeat(51))).toContain('1~50자');
  });
});

describe('httpTenantRoleApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('경로와 본문 — 고객사는 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpTenantRoleApi.create({ roleName: '근태 담당', permissions: ['EMP_READ_ALL'] });
    await httpTenantRoleApi.update('CUSTOM_001', { roleName: '근태', permissions: [] });
    await httpTenantRoleApi.addMember('CUSTOM_001', 'hr01');
    await httpTenantRoleApi.removeMember('CUSTOM_001', 'hr01');
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => [c[1].method, c[0]])).toEqual([
      ['POST', '/api/admin/roles'], ['PUT', '/api/admin/roles/CUSTOM_001'],
      ['POST', '/api/admin/roles/CUSTOM_001/members'], ['DELETE', '/api/admin/roles/CUSTOM_001/members/hr01'],
    ]);
    expect(JSON.parse(String(calls[0][1].body))).toEqual({ roleName: '근태 담당', permissions: ['EMP_READ_ALL'] });
    expect(JSON.parse(String(calls[2][1].body))).toEqual({ loginId: 'hr01' });
  });

  it('사번별 권한 목록 — 빈 조건은 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ rows: [], total: 0, page: 0, size: 50 }), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpTenantRoleApi.users({ q: '김', role: '', perm: 'ROLE_MANAGE', sort: 'permCount', desc: true, page: 1, size: 50 });
    await httpTenantRoleApi.users({});
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls[0][0]).toBe('/api/admin/roles/users?q=%EA%B9%80&perm=ROLE_MANAGE&sort=permCount&desc=true&page=1&size=50');
    expect(calls[1][0]).toBe('/api/admin/roles/users');
  });
});

describe('TenantRoleManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount() {
    const api = createMockTenantRoleApi();
    const toast = vi.fn();
    await act(async () => { root.render(<TenantRoleManager api={api} toast={toast} />); });
    await flush();
    await flush();
    return { api, toast };
  }
  const q = <T extends Element>(sel: string) => host.querySelector<T>(sel)!;
  const button = (label: string) => q<HTMLButtonElement>(`[aria-label="${label}"]`);
  const click = async (el: HTMLElement) => { await act(async () => { el.click(); }); await flush(); await flush(); };
  const submitModal = async () => {
    await act(async () => { q<HTMLFormElement>('.modal form').requestSubmit(); });
    await flush();
    await flush();
  };

  it('역할 추가 → 이름·권한 체크 → 목록 반영, 사용 안 하는 새 역할은 지운다', async () => {
    const { api, toast } = await mount();
    await click(button('역할 추가'));
    await act(async () => { type(q<HTMLInputElement>('[aria-label="역할 이름"]'), '근태 담당'); });
    await click(button('권한 EMP_READ_ALL'));
    await submitModal();
    expect(toast).toHaveBeenCalledWith('근태 담당 역할을 만들었어요');
    const created = (await api.list()).roles.find((r) => r.roleName === '근태 담당')!;
    expect(created).toMatchObject({ builtin: false, permissions: ['EMP_READ_ALL'], userCount: 0 });
    expect(q('[aria-label="역할 목록"]').textContent).toContain('근태 담당');
    await click(button('근태 담당 삭제'));
    expect((await api.list()).roles.some((r) => r.roleName === '근태 담당')).toBe(false);
  });

  it('기본 역할은 삭제 버튼이 없고, 그룹 관리자 권한은 체크를 막는다', async () => {
    await mount();
    expect(host.querySelector('[aria-label="그룹 관리자 삭제"]')).toBeNull();
    await click(button('그룹 관리자 수정'));
    expect(q<HTMLInputElement>('[aria-label="권한 ROLE_MANAGE"]').disabled).toBe(true);
    expect(host.textContent).toContain('이 역할은 권한을 바꿀 수 없어요');
  });

  it('사용 중인 역할은 삭제를 막고 사용처를 보여 주며, 마지막 그룹 관리자는 뺄 수 없다', async () => {
    const { api, toast } = await mount();
    const created = await api.create({ roleName: '급여 담당', permissions: [] });
    await api.addMember(created.roleCode, 'hr01');
    await click(button('새로 고침'));
    expect(button('급여 담당 삭제').disabled).toBe(true);
    await click(button('급여 담당 사용처'));
    expect(q('[aria-label="사용처 목록"]').textContent).toContain('hr01');

    await click(button('hr01 빼기'));
    expect((await api.members(created.roleCode))).toHaveLength(0);

    await click(button('그룹 관리자 사용처'));
    await click(button('demo 빼기'));
    expect(toast).toHaveBeenCalledWith('마지막 그룹 관리자는 뺄 수 없어요. 다른 계정에 먼저 주세요');
    expect(await api.members('GROUP_ADMIN')).toHaveLength(1);
  });

  it('다른 법인 계정의 역할 회수는 법인 전환 전까지 막는다', async () => {
    const base = createMockTenantRoleApi();
    const removeMember = vi.fn(base.removeMember);
    const api = {
      ...base,
      members: async () => [{ enterCd: 'C002', enterName: '다른 가짜법인', loginId: 'same-id', active: true }],
      removeMember,
    };
    await act(async () => { root.render(<TenantRoleManager api={api} toast={vi.fn()} currentEnterCd="C001" />); });
    await flush();
    await click(button('인사담당자 사용처'));
    const remove = button('same-id 빼기');
    expect(remove.disabled).toBe(true);
    expect(remove.title).toContain('해당 법인으로 전환');
    await click(remove);
    expect(removeMember).not.toHaveBeenCalled();
  });

  describe('사번별 권한 목록 시트', () => {
    afterEach(() => { media.mobile = false; });
    const sheet = () => q('[aria-label="사번별 권한 목록"]');
    const ids = () => [...sheet().querySelectorAll('tbody tr > td:nth-child(4)')].map((td) => td.textContent?.trim());
    const select = async (label: string, value: string) => {
      const el = q<HTMLSelectElement>(`[aria-label="${label}"]`);
      await act(async () => { el.value = value; el.dispatchEvent(new Event('change', { bubbles: true })); });
      await flush();
      await flush();
    };

    it('검색·권한 필터·정렬', async () => {
      await mount();
      expect(ids()).toEqual(['demo', 'hr01', 'admin01']);
      await act(async () => { type(q<HTMLInputElement>('[aria-label="사번별 검색"]'), 'e0002'); });
      await flush();
      await flush();
      expect(ids()).toEqual(['hr01']);
      await act(async () => { type(q<HTMLInputElement>('[aria-label="사번별 검색"]'), ''); });
      await flush();
      await select('권한 필터', 'ROLE_MANAGE');
      expect(ids()).toEqual(['demo']);
      await select('권한 필터', '');
      await select('정렬', 'permCount:asc');
      expect(ids()).toEqual(['admin01', 'hr01', 'demo']);
      expect(q('[aria-label="사번별 합계"]').textContent).toContain('총 3명');
    });

    it('위 역할 표에서 역할을 고르면 시트가 그 역할로 걸러진다', async () => {
      await mount();
      await click(button('인사담당자 사번 보기'));
      expect(q<HTMLSelectElement>('[aria-label="역할 필터"]').value).toBe('HR');
      expect(ids()).toEqual(['demo', 'hr01']);
    });

    it('행을 펼치면 권한 이름과 출처 역할이 보이고, 행에서 역할을 주면 시트가 갱신된다', async () => {
      const { api, toast } = await mount();
      await click(button('demo 권한 펼치기'));
      const perms = q('[aria-label="demo 권한 목록"]').textContent ?? '';
      expect(perms).toContain('EMP_READ_ALL');
      expect(perms).toContain('전체 사원 조회');
      expect(perms).toContain('인사담당자');
      expect(perms).toContain('ROLE_MANAGE');
      expect(perms).toContain('그룹 관리자');

      await click(button('admin01 권한 펼치기'));
      expect(q('[aria-label="admin01 권한 목록"]').textContent).not.toContain('ROLE_MANAGE');
      await select('admin01 줄 역할', 'GROUP_ADMIN');
      await click(button('admin01 역할 주기'));
      expect(toast).toHaveBeenCalledWith('admin01 계정에 그룹 관리자 역할을 줬어요');
      expect(await api.members('GROUP_ADMIN')).toHaveLength(2);
      expect(q('[aria-label="admin01 권한 목록"]').textContent).toContain('ROLE_MANAGE');
      // 위 역할 표의 사용 수도 다시 읽는다.
      const adminRow = [...q('[aria-label="역할 목록"]').querySelectorAll('tbody tr')].find((tr) => tr.textContent?.includes('그룹 관리자'));
      expect(adminRow?.textContent).toContain('2명');
    });

    it('행에서 마지막 그룹 관리자를 빼면 서버 안내를 그대로 보여 준다', async () => {
      const { api, toast } = await mount();
      await click(button('demo 권한 펼치기'));
      await click(button('demo 그룹 관리자 빼기'));
      expect(toast).toHaveBeenCalledWith('마지막 그룹 관리자는 뺄 수 없어요. 다른 계정에 먼저 주세요');
      expect(await api.members('GROUP_ADMIN')).toHaveLength(1);
      // 자동 역할(직원)은 뺄 수 없다.
      expect(host.querySelector('[aria-label="demo 직원 빼기"]')).toBeNull();
    });

    it('휴대폰 화면에서는 표 대신 카드 목록', async () => {
      media.mobile = true;
      await mount();
      expect(sheet().tagName).toBe('UL');
      expect(sheet().querySelectorAll('li')).toHaveLength(3);
      expect(sheet().textContent).toContain('가짜 인사');
    });
  });
});
