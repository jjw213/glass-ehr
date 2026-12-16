import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { ApiError } from '../api/types';
import { createMockHrRecordApi, type HrRecordApi } from '../api/hrRecords';
import { LicenseExpiryWidget } from './LicenseExpiryWidget';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

describe('LicenseExpiryWidget', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('만료 앞 자격을 만료일 빠른 순으로 보여 주고 남은 일수를 배지로 보여 준다', async () => {
    act(() => root.render(<LicenseExpiryWidget api={createMockHrRecordApi()} />));
    await flush();
    const rows = [...host.querySelectorAll('li.list__row')];
    expect(rows).toHaveLength(2); // 20일 뒤 만료 1건, 이미 지난 만료 1건 (유효기간 없는 건은 빠진다)
    expect(rows[0].textContent).toContain('지남'); // 이미 지난 만료가 만료일 빠른 순으로 먼저
    expect(rows[1].textContent).toContain('D-20');
    expect(host.querySelector('[aria-label="30일 안에 만료되는 자격"]')?.textContent).toContain('예시');
  });

  it('일수 안에 만료되는 자격이 없으면 안내 문구를 보여 준다', async () => {
    const api: HrRecordApi = { ...createMockHrRecordApi(), expiringLicenses: async () => [] };
    act(() => root.render(<LicenseExpiryWidget api={api} />));
    await flush();
    expect(host.querySelectorAll('li.list__row')).toHaveLength(0);
    expect(host.textContent).toContain('만료되는 자격이 없어요');
  });

  it('조회 권한이 없으면(403) 위젯을 보여주지 않는다', async () => {
    const api: HrRecordApi = { ...createMockHrRecordApi(), expiringLicenses: async () => { throw new ApiError(403, '권한이 없어요'); } };
    act(() => root.render(<LicenseExpiryWidget api={api} />));
    await flush();
    expect(host.textContent).toBe('');
  });
});