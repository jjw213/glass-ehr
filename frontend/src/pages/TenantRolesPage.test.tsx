// 역할·권한 화면 (#180)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockTenantRoleApi, httpTenantRoleApi, LOCK_ALWAYS_VIEW, LOCK_GROUP_ADMIN, validateRoleName } from '../api/tenantRoles';
import { ApiError } from '../api/types';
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
    await httpTenantRoleApi.resetPassword('hr01');
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => [c[1].method, c[0]])).toEqual([
      ['POST', '/api/admin/roles'], ['PUT', '/api/admin/roles/CUSTOM_001'],
      ['POST', '/api/admin/roles/CUSTOM_001/members'], ['DELETE', '/api/admin/roles/CUSTOM_001/members/hr01'],
      ['POST', '/api/admin/users/hr01/password-reset'],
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

  it('회사 설정에 필요한 작업 권한을 새 역할과 기존 역할에 부여할 수 있다', async () => {
    const { api } = await mount();
    await api.create({ roleName: '기존 담당', permissions: [] });
    await click(button('역할 추가'));
    await act(async () => { type(q<HTMLInputElement>('[aria-label="역할 이름"]'), '신규 담당'); });
    await click(button('권한 EMP_WRITE'));
    await submitModal();
    expect((await api.list()).roles.find((r) => r.roleName === '신규 담당')?.permissions).toEqual(['EMP_WRITE']);

    await click(button('기존 담당 수정'));
    await click(button('권한 EMP_WRITE'));
    await submitModal();
    expect((await api.list()).roles.find((r) => r.roleName === '기존 담당')?.permissions).toEqual(['EMP_WRITE']);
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

    it('비밀번호 초기화 — 확인 창 뒤 임시 비밀번호를 한 번만 보여 주고 복사할 수 있다(#256)', async () => {
      const { api, toast } = await mount();
      const reset = vi.spyOn(api, 'resetPassword');
      const writeText = vi.fn(async () => undefined);
      Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
      const docButton = (text: string) => [...document.querySelectorAll<HTMLButtonElement>('button')].find((b) => b.textContent?.trim() === text)!;

      await click(button('hr01 비밀번호 초기화'));
      expect(reset).not.toHaveBeenCalled();
      expect(document.body.textContent).toContain('hr01) 계정의 비밀번호를 초기화할까요?');
      await click(docButton('초기화'));
      expect(reset).toHaveBeenCalledWith('hr01');
      const shown = document.querySelector('[aria-label="임시 비밀번호"]');
      expect(shown?.textContent).toBe('Demo-Pass-2345-Kq');
      expect(document.body.textContent).toContain('창을 닫으면 다시 볼 수 없어요');
      // 역할 표에도 '복사' 버튼이 있어 창 안에서 찾는다.
      await click([...shown!.closest('.form-grid')!.querySelectorAll<HTMLButtonElement>('button')].find((b) => b.textContent === '복사')!);
      expect(writeText).toHaveBeenCalledWith('Demo-Pass-2345-Kq');
      expect(toast).toHaveBeenCalledWith('임시 비밀번호를 복사했어요');
      await click(docButton('닫기'));
      expect(document.querySelector('[aria-label="임시 비밀번호"]')).toBeNull();
      expect(document.body.textContent).not.toContain('Demo-Pass-2345-Kq');
    });

    it('닫은 창의 초기화 응답이 다른 계정의 확인 창에 표시되지 않는다', async () => {
      const { api } = await mount();
      let finish!: () => void;
      vi.spyOn(api, 'resetPassword').mockImplementationOnce((loginId) => new Promise((resolve) => {
        finish = () => resolve({ loginId, temporaryPassword: 'Demo-Late-2345' });
      }));
      const modalButton = (label: string) => [...document.querySelectorAll<HTMLButtonElement>('.modal button')]
        .find((b) => b.textContent === label)!;
      await click(button('hr01 비밀번호 초기화'));
      await click(modalButton('초기화'));
      await click(modalButton('취소'));
      await click(button('admin01 비밀번호 초기화'));
      await act(async () => { finish(); });
      expect(document.body.textContent).toContain('admin01) 계정의 비밀번호를 초기화할까요?');
      expect(document.body.textContent).not.toContain('Demo-Late-2345');
      expect(modalButton('복사')).toBeUndefined();
      expect(modalButton('초기화').disabled).toBe(false);
    });

    it('비밀번호 초기화 실패는 서버 안내를 보여 주고 임시 비밀번호 창을 열지 않는다', async () => {
      const { api, toast } = await mount();
      vi.spyOn(api, 'resetPassword').mockRejectedValue(new ApiError(400, "내 비밀번호는 사용자 메뉴의 '비밀번호 변경'에서 바꿔 주세요"));
      await click(button('demo 비밀번호 초기화'));
      await click([...document.querySelectorAll<HTMLButtonElement>('button')].find((b) => b.textContent?.trim() === '초기화')!);
      expect(toast).toHaveBeenCalledWith("내 비밀번호는 사용자 메뉴의 '비밀번호 변경'에서 바꿔 주세요");
      expect(document.querySelector('[aria-label="임시 비밀번호"]')).toBeNull();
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

  describe('화면별 조회·저장·삭제 표 (#251)', () => {
    const tab = async (name: string) => {
      const el = [...host.querySelectorAll<HTMLButtonElement>('[role="tab"]')].find((b) => b.textContent === name)!;
      await click(el);
    };
    const box = (label: string) => q<HTMLInputElement>(`[aria-label="${label}"]`);
    const pickRole = async (code: string) => {
      const el = q<HTMLSelectElement>('[aria-label="화면 권한 역할"]');
      await act(async () => { el.value = code; el.dispatchEvent(new Event('change', { bubbles: true })); });
      await flush();
    };

    it('급여 미구독이면 역할·기능·옮긴 화면을 숨기고 저장할 때 기존 화면 권한을 보존한다', async () => {
      const api = createMockTenantRoleApi();
      const defs = await api.list();
      defs.roles.push({ ...defs.roles[0], roleCode: 'PAYROLL', roleName: '급여담당' });
      defs.permissions.push({ permCode: 'PAYROLL_CLOSE', permName: '급여 마감' });
      defs.roles[0].permissions.push('PAYROLL_CLOSE');
      vi.spyOn(api, 'list').mockResolvedValue(defs);
      const table = await api.screenPerms();
      table.groups.find((g) => g.name === '시스템관리')!.screens.push({
        screenId: 'payRuns', label: '급여 차수', moduleEnabled: false, hidden: false,
      });
      const retained = { screenId: 'payRuns', view: true, write: true, delete: false };
      table.roles.HR.push(retained);
      vi.spyOn(api, 'screenPerms').mockResolvedValue(table);
      const save = vi.spyOn(api, 'saveScreenPerms').mockResolvedValue({ roleCode: 'HR', perms: [], changed: 1, affectedUsers: 0 });
      await act(async () => { root.render(<TenantRoleManager api={api} payrollEnabled={false} toast={vi.fn()} />); });
      await flush();
      expect(host.textContent).toContain('인사담당자');
      expect(host.textContent).not.toMatch(/급여|PAYROLL/);
      await tab('화면 권한');
      await pickRole('HR');
      await click(button('시스템관리 펼치기'));
      expect(host.textContent).not.toContain('급여 차수');
      await click(box('메뉴 관리 조회'));
      await click(button('화면 권한 저장'));
      await click(button('저장 확인'));
      expect(save).toHaveBeenCalledWith('HR', expect.arrayContaining([retained]));
    });

    it('체크 → 저장(바뀐 칸 요약) → 영향받는 사용자 수 → 그 역할 사용자의 화면·버튼 권한이 바뀐다', async () => {
      const { api, toast } = await mount();
      await tab('화면 권한');
      await pickRole('HR');
      // 대메뉴는 접혀 있다가 펼치면 화면이 보인다.
      expect(host.querySelector('[aria-label="메뉴 관리 저장"]')).toBeNull();
      await click(button('시스템관리 펼치기'));
      expect(box('메뉴 관리 조회').checked).toBe(false);
      // 저장을 켜면 조회도 자동으로 켜진다.
      await click(box('메뉴 관리 저장'));
      expect(box('메뉴 관리 조회').checked).toBe(true);
      expect(q('[aria-label="바뀐 칸 수"]').textContent).toBe('바뀐 칸 2개');

      await click(button('화면 권한 저장'));
      const summary = q('[aria-label="바뀐 칸 요약"]').textContent ?? '';
      expect(summary).toContain('메뉴 관리 조회 켜짐');
      expect(summary).toContain('메뉴 관리 저장 켜짐');
      await click(button('저장 확인'));
      expect(toast).toHaveBeenCalledWith('인사담당자 화면 권한을 저장했어요');
      expect(q('[aria-label="저장 결과"]').textContent).toContain('바뀐 칸 2개, 영향받는 사용자 2명');

      // 그 역할 사용자(hr01)의 화면 권한이 바뀐다 — 사번별 목록에서 확인.
      const hr01 = (await api.users({ q: 'hr01' })).rows[0];
      expect(hr01.screens.find((s) => s.screenId === 'menus')).toMatchObject({ view: true, write: true, delete: false, fromRoles: ['HR'] });
      await tab('역할·사번');
      await click(button('hr01 권한 펼치기'));
      const row = [...q('[aria-label="hr01 화면 권한"]').querySelectorAll('tbody tr')].find((tr) => tr.textContent?.includes('메뉴 관리'));
      expect(row?.textContent).toContain('인사담당자');
    });

    it('대메뉴 단위 일괄 체크는 저장·삭제와 조회를 함께 켜고, 조회를 끄면 저장·삭제도 꺼진다', async () => {
      await mount();
      await tab('화면 권한');
      await pickRole('EMPLOYEE');
      await click(button('인사 펼치기'));
      await click(box('인사 전체 삭제'));
      expect(box('인사정보 삭제').checked).toBe(true);
      expect(box('조직도 삭제').checked).toBe(true);
      expect(box('조직도 조회').checked).toBe(true);
      await click(box('조직도 조회'));
      expect(box('조직도 삭제').checked).toBe(false);
      expect(box('인사 전체 삭제').checked).toBe(false);
    });

    it('잠금 방지: 그룹 관리자 관리 화면·홈 조회는 잠기고 안내하며, 서버 거부 안내를 그대로 보여 준다', async () => {
      const base = createMockTenantRoleApi();
      const api = { ...base, saveScreenPerms: vi.fn(async () => { throw new ApiError(409, '활성 그룹 관리자가 없어 권한을 바꿀 수 없어요. 그룹 관리자를 먼저 지정해 주세요'); }) };
      await act(async () => { root.render(<TenantRoleManager api={api} toast={vi.fn()} />); });
      await flush();
      await tab('화면 권한');
      await pickRole('GROUP_ADMIN');
      await click(button('시스템관리 펼치기'));
      await click(button('홈 펼치기'));
      expect(box('역할·권한 조회').disabled).toBe(true);
      expect(box('메뉴 관리 삭제').disabled).toBe(true);
      expect(box('메뉴 관리 삭제').title).toBe(LOCK_GROUP_ADMIN);
      expect(box('홈 조회').disabled).toBe(true);
      expect(q('[aria-label="잠금 방지 안내"]').textContent).toContain(LOCK_GROUP_ADMIN);
      // 일괄 해제해도 잠긴 칸은 켜진 채로 남는다.
      await click(box('시스템관리 전체 저장'));
      await click(box('시스템관리 전체 저장'));
      expect(box('역할·권한 저장').checked).toBe(true);
      expect(box('공통코드 저장').checked).toBe(false);

      // 일괄 저장을 켰다 끄면 조회는 켜진 채로 남아 바뀐 칸이 된다.
      expect(box('공통코드 조회').checked).toBe(true);
      await click(button('화면 권한 저장'));
      await click(button('저장 확인'));
      expect(q('[role="alert"]').textContent).toContain('활성 그룹 관리자가 없어');
    });

    it('서버(가짜 API)도 잠금 방지 칸을 빼면 거부한다', async () => {
      const api = createMockTenantRoleApi();
      await expect(api.saveScreenPerms('GROUP_ADMIN', [
        { screenId: 'home', view: true, write: false, delete: false }, { screenId: 'settings', view: true, write: false, delete: false },
      ])).rejects.toThrow(LOCK_GROUP_ADMIN);
      await expect(api.saveScreenPerms('HR', [{ screenId: 'home', view: true, write: false, delete: false }])).rejects.toThrow(LOCK_ALWAYS_VIEW);
    });

    it('역할 복사: 기존 역할을 원본으로 기능·화면 권한을 복사하고, 작업 권한은 목록에 숨기되 값은 유지한다', async () => {
      const { api, toast } = await mount();
      await click(button('인사담당자 복사'));
      expect(q<HTMLInputElement>('[aria-label="역할 이름"]').value).toBe('인사담당자 복사본');
      expect(host.querySelector('[aria-label="권한 EMP_WRITE"]')).toBeNull();
      expect(box('권한 EMP_READ_ALL').checked).toBe(true);
      await submitModal();
      expect(toast).toHaveBeenCalledWith('인사담당자 복사본 역할을 복사해 만들었어요');
      const copy = (await api.list()).roles.find((r) => r.roleName === '인사담당자 복사본')!;
      expect(copy.permissions).toEqual(['EMP_READ_ALL', 'EMP_WRITE']);
      const t = await api.screenPerms();
      expect(t.roles[copy.roleCode]).toEqual(t.roles.HR);
    });
  });
});
