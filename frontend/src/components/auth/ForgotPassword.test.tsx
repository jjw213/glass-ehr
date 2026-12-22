// 비밀번호 찾기(#257): 회사·아이디 요청 → 같은 안내, 발송 기능 꺼짐 → 관리자 안내, SSO 강제 → SSO 안내
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PasswordResetApi } from '../../api/passwordReset';
import { RESET_DISABLED_MESSAGE } from '../../api/passwordReset';
import { ApiError } from '../../api/types';
import { ForgotPassword } from './ForgotPassword';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const COMPANIES = [
  { enterCd: 'C001', enterName: '가짜법인 A' },
  { enterCd: 'C002', enterName: '가짜법인 B' },
] as Parameters<typeof ForgotPassword>[0]['companies'];
const SENT = '등록된 메일이 있으면 비밀번호 재설정 링크를 보냈어요. 메일함을 확인해 주세요';

describe('비밀번호 찾기', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: { [K in keyof PasswordResetApi]: ReturnType<typeof vi.fn> };
  const onBack = vi.fn();

  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    api = {
      available: vi.fn().mockResolvedValue({ enabled: true }),
      request: vi.fn().mockResolvedValue({ result: 'SENT', message: SENT }),
      rule: vi.fn(), confirm: vi.fn(),
    };
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.clearAllMocks(); });

  const render = async (enterCd = '') => {
    await act(async () => {
      root.render(<ForgotPassword api={api as unknown as PasswordResetApi} companies={COMPANIES} enterCd={enterCd}
        loginId="" onBack={onBack} />);
    });
  };
  const type = (label: string, value: string) => act(() => {
    const el = host.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!;
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  });
  const choose = (value: string) => act(() => {
    const el = host.querySelector<HTMLSelectElement>('select[aria-label="회사"]')!;
    Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('change', { bubbles: true }));
  });
  const submit = async () => { await act(async () => { host.querySelector<HTMLButtonElement>('button[type="submit"]')!.click(); }); };

  it('회사와 아이디로 요청하면 존재 여부와 무관한 안내를 보여 준다', async () => {
    await render();
    await submit();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('회사를 선택해 주세요.');
    choose('C002');
    await submit();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('아이디를 입력해 주세요.');
    type('아이디', ' emp1 ');
    await submit();
    expect(api.request).toHaveBeenCalledWith('C002', 'emp1');
    expect(host.querySelector('[role="status"]')?.textContent).toBe(SENT);
    expect(host.textContent).not.toContain('@');
  });

  it('SSO 강제 고객사면 서버 안내 문구를 그대로 보여 준다', async () => {
    api.request.mockResolvedValue({ result: 'SSO_REQUIRED', message: '이 회사는 회사 계정(SSO)으로 로그인해요' });
    await render('C001');
    type('아이디', 'emp1');
    await submit();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('SSO');
  });

  it('발송 기능이 꺼져 있으면 회사 관리자에게 초기화를 요청하라고 안내한다', async () => {
    api.available.mockResolvedValue({ enabled: false });
    await render('C001');
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(RESET_DISABLED_MESSAGE);
    expect(host.querySelector('input[aria-label="아이디"]')).toBeNull();
  });

  it('요청 중 꺼짐(503)이면 같은 안내, 요청 횟수 초과면 서버 문구', async () => {
    api.request.mockRejectedValueOnce(new ApiError(429, '요청이 많아요. 잠시 뒤에 다시 시도해 주세요', 'TOO_MANY_REQUESTS'));
    await render('C001');
    type('아이디', 'emp1');
    await submit();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('요청이 많아요. 잠시 뒤에 다시 시도해 주세요');
    api.request.mockRejectedValueOnce(new ApiError(503, 'x', 'MAIL_DISABLED'));
    await submit();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(RESET_DISABLED_MESSAGE);
  });

  it('로그인으로 돌아간다', async () => {
    await render('C001');
    act(() => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes('로그인으로'))!.click());
    expect(onBack).toHaveBeenCalled();
  });
});
