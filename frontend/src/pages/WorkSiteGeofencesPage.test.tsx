import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockGeofenceApi, geofenceOn, validateGeofence } from '../api/geofences';
import { GeofenceManager } from './WorkSiteGeofencesPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/* 날짜·좌표는 가짜 값(2099년, 임의 지점) */
const TODAY = '2099-03-02';
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: HTMLElement, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text)!;
const input = (host: HTMLElement, label: string) => host.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!;
const type = (el: HTMLInputElement, value: string) => {
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!;
  setter.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
};

describe('사업장 좌표 입력 검사 (#73)', () => {
  const ok = { siteCode: 'S01', latitude: 37.5, longitude: 127, radiusM: 200, validFrom: TODAY };
  it('범위와 시작일을 검사한다', () => {
    expect(validateGeofence(ok, TODAY)).toBeNull();
    expect(validateGeofence({ ...ok, latitude: 91 }, TODAY)).toContain('위도');
    expect(validateGeofence({ ...ok, longitude: -181 }, TODAY)).toContain('경도');
    expect(validateGeofence({ ...ok, radiusM: 9 }, TODAY)).toContain('반경');
    expect(validateGeofence({ ...ok, radiusM: 10 }, TODAY)).toBeNull();
    expect(validateGeofence({ ...ok, validFrom: '2099-03-01' }, TODAY)).toContain('시작일');
  });
  it('새 기준점은 이전 기준점을 시작일에 닫는다', async () => {
    const api = createMockGeofenceApi(() => TODAY);
    await api.save(ok);
    const d = await api.save({ ...ok, radiusM: 300, validFrom: '2099-03-10' });
    expect(geofenceOn(d.geofences, 'S01', '2099-03-09')?.radiusM).toBe(200);
    expect(geofenceOn(d.geofences, 'S01', '2099-03-10')?.radiusM).toBe(300);
    await expect(api.save({ ...ok, validFrom: '2099-03-05' })).rejects.toThrow('이미 있어요');
  });
});

describe('사업장 좌표·반경 화면 (#73)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('미등록 사업장에 기본 반경으로 기준점을 등록한다', async () => {
    const api = createMockGeofenceApi(() => TODAY);
    const toast = vi.fn();
    await act(async () => root.render(<GeofenceManager api={api} toast={toast} />));
    await flush();
    expect(host.textContent).toContain('미등록');
    await act(async () => button(host, '등록').click());
    expect(input(host, '반경').value).toBe('200');
    await act(async () => { type(input(host, '위도'), '37.5'); type(input(host, '경도'), '127.0'); });
    await act(async () => button(host, '저장').click());
    await flush();
    expect(toast).toHaveBeenCalledWith('사업장 좌표·반경을 저장했어요');
    expect(host.textContent).toContain('200m');
    expect(host.textContent).toContain(`${TODAY}부터`);
  });

  it('위도·경도가 없으면 저장하지 않는다', async () => {
    const api = createMockGeofenceApi(() => TODAY);
    const save = vi.spyOn(api, 'save');
    await act(async () => root.render(<GeofenceManager api={api} toast={vi.fn()} />));
    await flush();
    await act(async () => button(host, '등록').click());
    await act(async () => button(host, '저장').click());
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('위도·경도');
    expect(save).not.toHaveBeenCalled();
  });

  it('보관 기간(회사 설정)을 저장한다', async () => {
    const api = createMockGeofenceApi(() => TODAY);
    await act(async () => root.render(<GeofenceManager api={api} toast={vi.fn()} />));
    await flush();
    expect(input(host, '좌표 보관 일수').value).toBe('30');
    expect(input(host, '동의 이력 보관 연수').value).toBe('3');
    await act(async () => type(input(host, '좌표 보관 일수'), '14'));
    await act(async () => button(host, '보관 기간 저장').click());
    await flush();
    expect((await api.list()).retention).toEqual({ coordRetentionDays: 14, consentRetentionYears: 3, saved: true });
  });
});
