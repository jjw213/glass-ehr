import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockEnterSettingApi, httpEnterSettingApi, validateSetting } from '../api/enterSettings';
import { createMockTenantSettingApi, httpTenantSettingApi } from '../api/tenantSettings';
import { canManageEnterSettings, navGroupsFor } from '../nav';
import { EnterSettingManager } from './EnterSettingsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('회사 설정 메뉴', () => {
  it('시스템관리 아래, 인사담당자·관리자에게만', () => {
    expect(canManageEnterSettings('HR')).toBe(true);
    expect(canManageEnterSettings('ADMIN')).toBe(true);
    expect(canManageEnterSettings('EMPLOYEE')).toBe(false);
    expect(navGroupsFor('ADMIN').find((g) => g.module.id === 'system')!.items.map((n) => n.id)).toContain('enterSettings');
  });
});

describe('validateSetting', () => {
  const s = { label: '상시근로자 수', unit: '명', min: 1, max: 100 };
  it('적용 시작일·정수 범위를 검사한다', () => {
    expect(validateSetting(s, '', '10')).toBe('적용 시작일을 넣어 주세요');
    expect(validateSetting(s, '2099-01-01', '0')).toContain('1~100명');
    expect(validateSetting(s, '2099-01-01', '1.5')).toContain('정수');
    expect(validateSetting(s, '2099-01-01', '')).toContain('정수');
    expect(validateSetting(s, '2099-01-01', '100')).toBeNull();
  });
});

describe('httpEnterSettingApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('법인 코드를 보내지 않고 키·적용 시작일·값만 보낸다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpEnterSettingApi.update('WORKPLACE_REGULAR_HEADCOUNT', { effectiveFrom: '2099-01-01', value: 12 });
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/enter-settings/WORKPLACE_REGULAR_HEADCOUNT');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual({ effectiveFrom: '2099-01-01', value: 12 });
  });
});

describe('EnterSettingManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount() {
    const api = createMockEnterSettingApi(() => '2099-06-01');
    const toast = vi.fn();
    await act(async () => { root.render(<EnterSettingManager api={api} toast={toast} />); });
    await flush();
    await flush();
    return { api, toast };
  }
  const button = (label: string) => host.querySelector<HTMLButtonElement>(`[aria-label="${label}"]`)!;
  const submitModal = async () => {
    await act(async () => { host.querySelector<HTMLFormElement>('.modal form')!.requestSubmit(); });
    await flush();
    await flush();
  };

  it('1주 시작 요일을 저장하면 다시 계산할 기간을 안내한다(#355)', async () => {
    const { api } = await mount();
    const impact = vi.spyOn(api, 'weekStartImpact');
    await act(async () => { button('1주 시작 요일(1=월 … 7=일) 수정').click(); });
    await act(async () => {
      type(host.querySelector<HTMLInputElement>('[aria-label="적용 시작일"]')!, '2099-05-06');
      type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '7');
    });
    await submitModal();
    expect(impact).toHaveBeenCalledWith('2099-05-06');
    expect(host.textContent).toContain('1주 시작 요일이 바뀌었어요');
    expect(host.textContent).toContain('2099-05-06 ~ 2099-06-01 의 저장된 근무 집계를 다시 계산해야 해요');
  });

  it('타각 위치 지도를 켤 때는 외부 지도 제공자 전달 확인 창을 거쳐야 저장된다(#448)', async () => {
    const { api } = await mount();
    const update = vi.spyOn(api, 'update');
    const edit = () => act(async () => { button('타각 위치 지도 표시(1=켬, 0=끔) 수정').click(); });
    await edit();
    await act(async () => {
      type(host.querySelector<HTMLInputElement>('[aria-label="적용 시작일"]')!, '2099-06-01');
      type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '1');
    });
    await submitModal();
    expect(update).not.toHaveBeenCalled();
    const confirm = host.querySelector('[aria-label="타각 위치 지도 켜기 확인"]')!;
    expect(confirm.textContent).toContain('외부 지도 제공자(OpenStreetMap)로 전달돼요');
    // 취소하면 저장하지 않고 입력 창으로 돌아간다
    await act(async () => { [...confirm.querySelectorAll('button')].find((b) => b.textContent === '취소')!.click(); });
    expect(update).not.toHaveBeenCalled();
    expect(host.querySelector('.modal form')).not.toBeNull();
    await submitModal();
    await act(async () => { [...host.querySelectorAll('.modal button')].find((b) => b.textContent === '켜기')!.dispatchEvent(new MouseEvent('click', { bubbles: true })); });
    await flush();
    expect(update).toHaveBeenCalledWith('ATTENDANCE_PUNCH_MAP', { effectiveFrom: '2099-06-01', value: 1 });
    // 끌 때는 확인 없이 저장
    await edit();
    await act(async () => { type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '0'); });
    await submitModal();
    expect(host.querySelector('[aria-label="타각 위치 지도 켜기 확인"]')).toBeNull();
    expect(update).toHaveBeenLastCalledWith('ATTENDANCE_PUNCH_MAP', expect.objectContaining({ value: 0 }));
  });

  it('다른 설정을 저장하면 주 시작 요일 안내를 부르지 않는다', async () => {
    const { api } = await mount();
    const impact = vi.spyOn(api, 'weekStartImpact');
    await act(async () => { button('상시근로자 수 수정').click(); });
    await act(async () => {
      type(host.querySelector<HTMLInputElement>('[aria-label="적용 시작일"]')!, '2099-03-01');
      type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '12');
    });
    await submitModal();
    expect(impact).not.toHaveBeenCalled();
    expect(host.textContent).not.toContain('1주 시작 요일이 바뀌었어요');
  });

  it('미등록 표시(상시근로자 수는 기본값 없음, #171) → 상시근로자 수 수정 → 오늘 값·이력 반영', async () => {
    const { api, toast } = await mount();
    const firstRow = () => host.querySelector('tbody tr')!.textContent!;
    expect(firstRow()).toContain('상시근로자 수');
    expect(firstRow()).toContain('미등록');
    expect(firstRow()).not.toContain('기본값');
    expect(host.textContent).toContain('변경 이력이 없어요');

    await act(async () => { button('상시근로자 수 수정').click(); });
    await act(async () => {
      type(host.querySelector<HTMLInputElement>('[aria-label="적용 시작일"]')!, '2099-03-01');
      type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '12');
    });
    await submitModal();
    expect(toast).toHaveBeenCalledWith('상시근로자 수을(를) 저장했어요');
    expect(firstRow()).toContain('12명');
    expect(firstRow()).toContain('2099-03-01부터 12명');
    expect(firstRow()).not.toContain('기본값');
    expect(firstRow()).not.toContain('미등록');
    expect(host.querySelector('[aria-label="변경 이력"]')!.textContent).toContain('새로 등록 12명');
    expect((await api.history())[0]).toMatchObject({ key: 'WORKPLACE_REGULAR_HEADCOUNT', oldValue: null, newValue: 12 });
  });

  it('적용 시작일이 잘못되면 저장을 막고 날짜를 고친 뒤에만 저장한다', async () => {
    const { api } = await mount();
    const update = vi.spyOn(api, 'update');
    await act(async () => { button('상시근로자 수 수정').click(); });
    const date = host.querySelector<HTMLInputElement>('[aria-label="적용 시작일"]')!;
    await act(async () => {
      type(date, '2099-13-01');
      type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '12');
    });
    await submitModal();
    expect(update).not.toHaveBeenCalled();

    await act(async () => { type(date, '2099-03-01'); });
    await submitModal();
    expect(update).toHaveBeenCalledWith('WORKPLACE_REGULAR_HEADCOUNT', { effectiveFrom: '2099-03-01', value: 12 });
  });

  it('범위 밖 값은 저장하지 않고 알려 준다', async () => {
    const { api } = await mount();
    await act(async () => { button('상시근로자 수 수정').click(); });
    await act(async () => { type(host.querySelector<HTMLInputElement>('[aria-label="값"]')!, '0'); });
    await submitModal();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('1~1000000명');
    expect(await api.history()).toEqual([]);
  });

  it.each(['1.5', '-30'])('잘못된 숫자 %s를 다른 정수로 바꾸지 않고 거부한다', async (invalidValue) => {
    const { api } = await mount();
    await act(async () => { button('상시근로자 수 수정').click(); });
    const valueInput = host.querySelector<HTMLInputElement>('[aria-label="값"]')!;
    await act(async () => { type(valueInput, invalidValue); });
    expect(valueInput.value).toBe(invalidValue);
    await submitModal();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('사이 정수');
    expect(await api.history()).toEqual([]);
  });

  it('묶음별로 나눠 보고 이전·다음·칩으로 옮기며 해시에 남긴다, 검색은 묶음 상관없이 모은다(2026-12-26)', async () => {
    window.location.hash = 'enterSettings';
    await mount();
    const tableShown = (g: string) => !host.querySelector(`[aria-label="${g}"]`)!.closest('[hidden]');
    const tabs = () => [...host.querySelectorAll<HTMLButtonElement>('[role="tablist"] [role="tab"]')];
    const first = tabs()[0].textContent!;
    const second = tabs()[1].textContent!;
    expect(tabs().at(-1)!.textContent).toBe('변경 이력');
    expect(tableShown(first)).toBe(true);
    expect(tableShown(second)).toBe(false);
    const prev = [...host.querySelectorAll<HTMLButtonElement>('.settings-pager button')].find((b) => b.textContent?.includes('이전'))!;
    const next = [...host.querySelectorAll<HTMLButtonElement>('.settings-pager button')].find((b) => b.textContent?.includes('다음'))!;
    expect(prev.disabled).toBe(true);
    await act(async () => { next.click(); });
    expect(tableShown(second)).toBe(true);
    expect(tableShown(first)).toBe(false);
    expect(window.location.hash.startsWith('#enterSettings?')).toBe(true);
    expect(new URLSearchParams(window.location.hash.split('?')[1]).get('group')).toBe(second);
    expect(host.querySelector('.settings-pager')!.textContent).toContain(`2 / ${tabs().length}`);
    // 마지막 쪽(변경 이력)으로: 다음 버튼이 잠긴다
    await act(async () => { tabs().at(-1)!.click(); });
    const historyCard = () => [...host.querySelectorAll('.card')].find((c) => c.textContent?.includes('최근 것부터'))!;
    expect(historyCard().closest('[hidden]')).toBeNull();
    expect([...host.querySelectorAll<HTMLButtonElement>('.settings-pager button')].find((b) => b.textContent?.includes('다음'))!.disabled).toBe(true);
    // 검색: 칩·쪽 이동을 숨기고 맞는 설정만 모은다
    await act(async () => { type(host.querySelector<HTMLInputElement>('input[aria-label="설정 이름 검색"]')!, '주 52시간'); });
    expect(host.querySelector('[role="tablist"]')).toBeNull();
    expect(host.querySelector('.settings-pager')).toBeNull();
    expect(tableShown('운영 설정')).toBe(true);
    const visibleRows = [...host.querySelectorAll('[aria-label="운영 설정"] tbody tr')].filter((r) => !r.hasAttribute('hidden'));
    expect(visibleRows.map((r) => r.textContent)).toEqual([expect.stringContaining('주 52시간 근접 경고 기준')]);
    expect(historyCard().closest('[hidden]')).not.toBeNull();
    window.location.hash = '';
  });

  it('운영 설정 묶음이 따로 보이고, 고객사 설정은 tenantApi 가 있을 때(그룹 관리자)만 보인다', async () => {
    await mount();
    const ops = host.querySelector('[aria-label="운영 설정"]')!.textContent!;
    expect(ops).toContain('주 52시간 근접 경고 기준');
    expect(ops).toContain('서면합의서 첨부파일 최대 크기');
    expect(host.querySelector('[aria-label="규모"]')!.textContent).not.toContain('근로계약 만료 알림');
    expect(host.querySelector('[aria-label="고객사 설정"]')).toBeNull();
  });

  it('고객사 설정: 범위 밖 값은 거부하고 범위 안 값은 저장한다', async () => {
    const tenantApi = createMockTenantSettingApi();
    const toast = vi.fn();
    await act(async () => {
      root.render(<EnterSettingManager api={createMockEnterSettingApi(() => '2099-06-01')} toast={toast} tenantApi={tenantApi} />);
    });
    await flush();
    await flush();
    const table = () => host.querySelector('[aria-label="고객사 설정"]')!.textContent!;
    expect(table()).toContain('5회');
    expect(table()).toContain('기본값');
    await act(async () => { button('로그인 실패 허용 횟수 수정').click(); });
    const input = () => host.querySelector<HTMLInputElement>('[aria-label="고객사 설정 값"]')!;
    await act(async () => { type(input(), '2'); });
    await submitModal();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('3~10회');
    await act(async () => { type(input(), '7'); });
    await submitModal();
    expect(toast).toHaveBeenCalledWith('로그인 실패 허용 횟수을(를) 저장했어요');
    expect(table()).toContain('7회');
    expect((await tenantApi.list()).settings[0]).toMatchObject({ value: 7, custom: true });
  });
});

describe('httpTenantSettingApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('고객사 코드를 보내지 않고 값만 보낸다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpTenantSettingApi.update('AUTH_LOCK_MINUTES', 60);
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/tenant-settings/AUTH_LOCK_MINUTES');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual({ value: 60 });
  });
});
