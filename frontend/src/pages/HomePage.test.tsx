import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData, DashboardSummary } from '../api';
import type { DocSummary } from '../api/overtime';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #77 홈: Spring 요약이 있으면 인원 카드·추이, 없으면(권한 없음) 숨김. 휴가·일정·공지는 Spring 기능이 없어 숨김. */
let data: AppData;
let pending: DocSummary[] = [];
vi.mock('../state/store', () => ({
  useStore: () => ({ pendingCount: pending.length, pendingApprovals: pending, go: vi.fn(), toast: vi.fn(), dept: () => undefined }),
  useData: () => data,
}));
vi.mock('../components/PunchWidget', () => ({ PunchWidget: () => <div data-testid="punch-widget" /> }));
vi.mock('../components/WeeklyHoursWidget', () => ({ WeeklyHoursWidget: () => <div data-testid="weekly-hours-widget" /> }));
vi.mock('../components/LicenseExpiryWidget', () => ({ LicenseExpiryWidget: () => <div data-testid="license-expiry-widget" /> }));

const { HomePage } = await import('./HomePage');

const SUMMARY: DashboardSummary = {
  today: '2099-03-02', headcount: 42, hiredThisMonth: 3, presentToday: 21,
  // 2098-04 ~ 2099-03
  trend: Array.from({ length: 12 }, (_, i) => ({ month: i < 9 ? `2098-${String(i + 4).padStart(2, '0')}` : `2099-0${i - 8}`, hire: i, leave: 0 })),
};

const make = (dashboard: DashboardSummary | null): AppData => ({
  me: { loginId: 'emp1', empId: 1, name: '가짜사원', dept: '', role: 'EMPLOYEE', roles: [], permissions: [], enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001' }, companies: [],
  depts: [], dashboard,
  payslips: [], threads: [],
});

describe('HomePage', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('요약이 있으면 재직 인원·오늘 출근·추이를 보여 준다', () => {
    data = make(SUMMARY);
    act(() => root.render(<HomePage />));
    const text = host.textContent ?? '';
    expect(text).toContain('재직 인원');
    expect(text).toContain('42');
    expect(text).toContain('출근율 50%');
    expect(text).toContain('입사 · 퇴사 추이');
    expect(text).toContain('3월'); // 'YYYY-MM' → 'M월'
    expect(text).not.toContain('휴가 · 부재');
    expect(text).not.toContain('다가오는 일정');
    expect(text).not.toContain('공지사항');
  });

  it('요약을 볼 권한이 없으면(null) 인원 카드와 추이를 숨기고 결재 대기는 보인다', () => {
    data = make(null);
    act(() => root.render(<HomePage />));
    const text = host.textContent ?? '';
    expect(text).not.toContain('재직 인원');
    expect(text).not.toContain('입사 · 퇴사 추이');
    expect(text).toContain('내 결재 대기');
  });

  it('근태 모듈을 구독하지 않으면 홈의 근태 위젯을 마운트하지 않는다(#154)', () => {
    data = make(SUMMARY);
    data.me.modules = ['home', 'hr', 'payroll', 'approval', 'messages', 'system', 'settings'];
    act(() => root.render(<HomePage />));
    expect(host.querySelector('[data-testid="punch-widget"]')).toBeNull();
    expect(host.querySelector('[data-testid="weekly-hours-widget"]')).toBeNull();
  });

  it('급여를 구독하지 않은 고객사는 홈에 급여명세서 카드가 없다(#421)', () => {
    data = make(null);
    data.me.modules = ['home', 'hr', 'attendance', 'approval', 'messages', 'system', 'settings'];
    act(() => root.render(<HomePage />));
    expect(host.textContent).not.toContain('급여명세서');
    data.me.modules = ['home', 'hr', 'attendance', 'payroll', 'approval', 'messages', 'system', 'settings'];
    act(() => root.render(<HomePage key="2" />));
    expect(host.textContent).toContain('급여명세서');
  });

  it('결재 대기는 Spring 결재함의 내 차례 문서를 보여 준다(#79)', () => {
    data = make(null);
    pending = [{
      approvalId: 11, requestType: 'LEAVE', requestTypeLabel: '휴가', requestRef: 3, title: '연차 2099-03-05 (1일)',
      requester: { empId: 8, name: '가짜신청자' }, status: 'IN_PROGRESS', currentStepNo: 1, stepCount: 1,
      submittedAt: '2099-03-02T09:00:00', completedAt: null,
    }];
    act(() => root.render(<HomePage />));
    const text = host.textContent ?? '';
    expect(text).toContain('1건이 기다리고 있어요');
    expect(text).toContain('연차 2099-03-05 (1일)');
    expect(text).toContain('가짜신청자 · 휴가');
    pending = [];
  });
});
