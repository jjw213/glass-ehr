import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { DEMO_COMPANIES, DEMO_TENANT_CODE, mockApi } from './mock';

// 로그인 화면처럼 회사 코드로 고객사를 먼저 정한다(#153).
beforeEach(async () => { await mockApi.enterTenantCode(DEMO_TENANT_CODE); });
afterEach(async () => { await mockApi.logout(); });

describe('mockApi 고객사 식별(#153)', () => {
  it('회사 코드 전에는 법인 목록·로그인이 400, 틀린 코드는 404, 맞는 코드 뒤에는 목록을 준다', async () => {
    await mockApi.clearTenant();
    await expect(mockApi.enterCompanies()).rejects.toMatchObject({ status: 400 });
    await expect(mockApi.login('C001', 'hr', '1234')).rejects.toMatchObject({ status: 400 });
    expect(await mockApi.currentTenant()).toBeNull();
    await expect(mockApi.enterTenantCode('nope')).rejects.toMatchObject({ status: 404 });
    expect((await mockApi.enterTenantCode(DEMO_TENANT_CODE)).source).toBe('CODE');
    await expect(mockApi.enterCompanies()).resolves.toEqual(DEMO_COMPANIES);
  });

  it('로그인 뒤에는 세션 고객사이고 로그아웃하면 다시 미식별', async () => {
    await mockApi.login('C001', 'hr', '1234');
    expect((await mockApi.currentTenant())?.source).toBe('SESSION');
    await mockApi.logout();
    expect(await mockApi.currentTenant()).toBeNull();
  });
});

describe('mockApi.login (데모 계정)', () => {
  it('hr / 1234 로 로그인된다', async () => {
    await expect(mockApi.login('C001', 'hr', '1234')).resolves.toBeUndefined();
  });

  it('비밀번호가 틀리면 거부한다', async () => {
    await expect(mockApi.login('C001', 'hr', 'wrong')).rejects.toThrow();
  });

  it('소속이 아닌 회사로는 같은 문구로 거부한다(#120)', async () => {
    await expect(mockApi.login('C002', 'hr', '1234')).rejects.toMatchObject({ status: 401, message: '아이디 또는 비밀번호가 맞지 않아요' });
  });
});

describe('mockApi 법인 (#120 데모도 Spring 과 같은 모양)', () => {
  it('회사 목록은 둘 이상이라 로그인 화면에 선택 칸이 보인다', async () => {
    await expect(mockApi.enterCompanies()).resolves.toEqual(DEMO_COMPANIES);
    expect(DEMO_COMPANIES.length).toBeGreaterThan(1);
  });

  it('데모 계정은 그룹 관리자라 전환하면 현재 법인이 바뀌고 주체 법인은 그대로다', async () => {
    await mockApi.login('C001', 'hr', '1234');
    const before = await mockApi.bootstrap();
    expect(before.me).toMatchObject({ enterCd: 'C001', homeEnterCd: 'C001', enterName: DEMO_COMPANIES[0].enterName });
    expect(before.me.permissions).toContain('ENTER_SWITCH');
    expect(before.companies).toEqual(DEMO_COMPANIES);

    await mockApi.switchEnter('C002');
    const after = await mockApi.bootstrap();
    expect(after.me).toMatchObject({ enterCd: 'C002', homeEnterCd: 'C001', enterName: DEMO_COMPANIES[1].enterName });
  });

  it('없는 법인으로는 전환되지 않고 404', async () => {
    await mockApi.login('C001', 'hr', '1234');
    await expect(mockApi.switchEnter('ZZ99')).rejects.toMatchObject({ status: 404 });
    expect((await mockApi.bootstrap()).me.enterCd).toBe('C001');
  });
});
