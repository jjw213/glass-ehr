import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { accountCandidateSearch, createMockAppUserApi, createdCsv, validateLoginId } from '../api/appUsers';
import { navGroupsFor } from '../nav';
import { AppUserManager } from './AppUsersPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #444 로그인 계정 화면. 사원·아이디·비밀번호는 모두 가짜 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);
const rows = (host: ParentNode) => [...host.querySelectorAll('[aria-label="로그인 계정 목록"] tbody tr')];

describe('로그인 계정 메뉴·검사', () => {
  it('ROLE_MANAGE 권한이 있을 때만 시스템관리 아래에 보인다', () => {
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'system')?.items.map((n) => n.id) ?? [];
    expect(items(['ROLE_MANAGE'])).toContain('appUsers');
    expect(items(['EMP_WRITE'])).not.toContain('appUsers');
  });
  it('아이디는 공백 없이 50자까지, 비우면 사번을 쓴다', () => {
    expect(validateLoginId('')).toBeNull();
    expect(validateLoginId('E002')).toBeNull();
    expect(validateLoginId('a b')).toContain('공백');
    expect(validateLoginId('x'.repeat(51))).toContain('50자');
    // 관리 API 경로로 넘길 수 없는 문자(사용 중지·잠금 풀기가 400 으로 막힌다)
    for (const bad of ['a/b', 'a\\b', 'a;b', 'a%2Fb', '.', '..']) expect(validateLoginId(bad)).toContain('쓸 수 없어요');
    expect(validateLoginId('kim.minsu')).toBeNull();
  });
  it('계정 만들기 사원 선택은 인사 검색 대신 계정 관리 API 의 계정 없음 목록에서 찾는다', async () => {
    const api = createMockAppUserApi();
    const list = vi.spyOn(api, 'list');
    const picker = accountCandidateSearch(api);
    const page = await picker.search({ q: '가짜' });
    expect(list).toHaveBeenCalledWith('NONE', '가짜');
    expect(page.items.map((e) => e.name)).toEqual(['가짜직원']);
    expect(page.total).toBe(1);
    expect((await picker.byIds([2])).map((e) => e.empNo)).toEqual(['E002']);
  });
  it('결과 표는 임시 비밀번호와 메일 발송을 구분한다', () => {
    const csv = createdCsv([
      { empId: 2, empNo: 'E002', empName: '가짜직원', loginId: 'E002', method: 'TEMP', temporaryPassword: 'Mock-1' },
      { empId: 4, empNo: 'E004', empName: '가짜메일', loginId: 'mail4', method: 'MAIL', temporaryPassword: null },
      { empId: 5, empNo: 'E005', empName: '가짜회사계정', loginId: 'sso5', method: 'SSO', temporaryPassword: null },
    ]);
    expect(csv).toContain('E002,가짜직원,E002,임시 비밀번호,Mock-1');
    expect(csv).toContain('E004,가짜메일,mail4,설정 메일 발송,');
    expect(csv).toContain('E005,가짜회사계정,sso5,회사 계정(SSO) 로그인,');
  });
});

describe('AppUserManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  const render = (api = createMockAppUserApi(), reset = vi.fn(), save = vi.fn()) => {
    act(() => root.render(<AppUserManager api={api} resetPassword={reset} toast={vi.fn()} myLoginId="admin" save={save} />));
    return { api, reset, save };
  };

  it('처음엔 계정 없는 재직자만 보이고, 만들면 임시 비밀번호를 한 번 보여 준다', async () => {
    render();
    await flush();
    expect(rows(host)).toHaveLength(1);
    expect(rows(host)[0].textContent).toContain('가짜직원');
    await act(async () => button(rows(host)[0], '만들기')!.click());
    const form = document.querySelector('[aria-label="로그인 계정 만들기"]')!;
    await act(async () => button(form, '만들기')!.click());
    await flush();
    expect(document.body.textContent).toContain('Mock-Temp-Pass-1');
    expect(document.body.textContent).toContain('다시 볼 수 없어요');
    act(() => button(document.body, '닫기')!.click());
    expect(document.body.textContent).not.toContain('Mock-Temp-Pass-1');
    expect(rows(host)).toHaveLength(0);
  });

  it('회사 이메일이 있으면 설정 메일로 만들고 비밀번호를 보여 주지 않는다', async () => {
    const api = createMockAppUserApi({ emails: [2] });
    const created = await api.create([{ empId: 2 }]);
    expect(created[0]).toMatchObject({ loginId: 'E002', method: 'MAIL', temporaryPassword: null });
  });

  it('아이디 중복·다른 법인 사원·이미 계정 있는 사원은 거부한다', async () => {
    const api = createMockAppUserApi({ otherEnterEmpIds: [99] });
    await expect(api.create([{ empId: 2, loginId: 'admin' }])).rejects.toThrow('이미 쓰는 아이디');
    await expect(api.create([{ empId: 99 }])).rejects.toMatchObject({ status: 404 });
    await expect(api.create([{ empId: 1 }])).rejects.toThrow('이미 로그인 계정');
  });

  it('내 계정에는 사용 중지 버튼이 없고, 마지막 그룹 관리자 사용 중지는 서버가 막는다', async () => {
    const api = createMockAppUserApi();
    render(api);
    await flush();
    act(() => button(host, '사용 중')!.click());
    await flush();
    const mine = rows(host).find((r) => r.textContent?.includes('admin'))!;
    expect(button(mine, '사용 중지')).toBeUndefined();
    expect(button(mine, '비밀번호 초기화')).toBeUndefined();
    await expect(api.deactivate('admin')).rejects.toThrow('내 계정');
  });

  it('잠긴 계정의 잠금을 풀고, 사용 중지했다가 다시 사용하게 한다', async () => {
    const api = createMockAppUserApi();
    render(api);
    await flush();
    act(() => button(host, '잠김')!.click());
    await flush();
    expect(rows(host)).toHaveLength(1);
    await act(async () => button(rows(host)[0], '잠금 풀기')!.click());
    await flush();
    expect(rows(host)).toHaveLength(0);
    await api.deactivate('E003');
    expect((await api.list('INACTIVE', ''))[0].loginId).toBe('E003');
    await api.activate('E003');
    expect(await api.list('INACTIVE', '')).toHaveLength(0);
  });

  it('비밀번호 초기화 결과를 한 번 보여 준다', async () => {
    const reset = vi.fn().mockResolvedValue({ loginId: 'E003', temporaryPassword: 'Mock-Reset-2' });
    render(createMockAppUserApi(), reset);
    await flush();
    act(() => button(host, '전체')!.click());
    await flush();
    const locked = rows(host).find((r) => r.textContent?.includes('가짜잠김'))!;
    act(() => button(locked, '비밀번호 초기화')!.click());
    await act(async () => button(document.body, '초기화')!.click());
    await flush();
    expect(reset).toHaveBeenCalledWith('E003');
    expect(document.body.textContent).toContain('Mock-Reset-2');
  });

  it('자동으로 만든 계정과 퇴직으로 막힌 계정을 표시한다 (#445)', async () => {
    const api = createMockAppUserApi({ rows: [
      { empId: 8, empNo: 'E008', empName: '가짜자동', deptName: null, empStatus: 'ACTIVE', loginId: 'E008', active: true, locked: false, lastLoginAt: null, passwordMustChange: false, roles: [], autoCreated: true, autoBlock: null, firstPasswordNeeded: true },
      { empId: 9, empNo: 'E009', empName: '가짜퇴사', deptName: null, empStatus: 'RETIRED', loginId: 'E009', active: false, locked: false, lastLoginAt: null, passwordMustChange: false, roles: [], autoCreated: false, autoBlock: 'RETIRED', firstPasswordNeeded: false },
    ] });
    render(api);
    await flush();
    act(() => button(host, '전체')!.click());
    await flush();
    const auto = rows(host).find((r) => r.textContent?.includes('가짜자동'))!;
    expect(auto.textContent).toContain('자동으로 만듦');
    expect(auto.textContent).toContain('첫 비밀번호 안내 필요');
    expect(auto.textContent).not.toContain('퇴직으로 막힘');
    const retired = rows(host).find((r) => r.textContent?.includes('가짜퇴사'))!;
    expect(retired.textContent).toContain('퇴직으로 막힘');
    expect(retired.textContent).not.toContain('자동으로 만듦');
  });

  it('여러 명 결과는 한 번만 내려받는다', async () => {
    const api = createMockAppUserApi({ rows: [
      { empId: 5, empNo: 'E005', empName: '가짜오', deptName: null, empStatus: 'ACTIVE', loginId: null, active: null, locked: null, lastLoginAt: null, passwordMustChange: null, roles: [] },
      { empId: 6, empNo: 'E006', empName: '가짜육', deptName: null, empStatus: 'ON_LEAVE', loginId: null, active: null, locked: null, lastLoginAt: null, passwordMustChange: null, roles: [] },
      { empId: 7, empNo: 'E007', empName: '가짜퇴직', deptName: null, empStatus: 'RETIRED', loginId: null, active: null, locked: null, lastLoginAt: null, passwordMustChange: null, roles: [] },
    ] });
    const { save } = render(api);
    await flush();
    // 퇴직자는 계정 없음 목록에 나오지 않는다
    expect(rows(host)).toHaveLength(2);
    act(() => button(host, '계정 만들기')!.click());
    // 사원 선택 부품 대신 행의 만들기와 같은 경로로 두 명을 고른 상태를 만든다
    act(() => button(document.body, '닫기')!.click());
    await act(async () => button(rows(host)[0], '만들기')!.click());
    const created = await api.create([{ empId: 6 }]);
    expect(created).toHaveLength(1);
    await act(async () => button(document.querySelector('[aria-label="로그인 계정 만들기"]')!, '만들기')!.click());
    await flush();
    // 한 명 결과는 내려받기 없이 화면에서만 본다
    expect(button(document.body, '결과 내려받기')).toBeUndefined();
    expect(save).not.toHaveBeenCalled();
  });
});
