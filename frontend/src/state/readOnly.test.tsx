import { act, type ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it } from 'vitest';
import { Actions } from '../components/ui/Actions';
import { visibleModules } from '../api/bootstrap';
import { ModuleEndingBanner, ReadOnlyBanner,ReadOnlyCtx, ReadOnlyTag, readOnlyDaysLeft, readOnlyLabel, readOnlyOf, SensitivePurgeBanner } from './readOnly';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mount = (node: ReactNode) => {
  const host = document.createElement('div');
  const root = createRoot(host);
  act(() => root.render(node));
  return { host, unmount: () => act(() => root.unmount()) };
};

describe('읽기 전용 모듈 화면 (#428)', () => {
  it('보이는 모듈 = 켜짐 + 읽기 전용, 이전 서버(modules 없음)는 그대로', () => {
    expect(visibleModules({ modules: ['home', 'hr'], readOnlyModules: { attendance: '2027-01-31' } }))
      .toEqual(['home', 'hr', 'attendance']);
    expect(visibleModules({ modules: ['home'] })).toEqual(['home']);
    expect(visibleModules({})).toBeUndefined();
  });

  it('화면 모듈이나 needs 모듈이 읽기 전용이면 그 정보, 아니면 null', () => {
    expect(readOnlyOf('workPatterns', { attendance: '2027-01-31' })).toEqual({ module: 'attendance', until: '2027-01-31' });
    expect(readOnlyOf('people', { attendance: '2027-01-31' })).toBeNull();
    expect(readOnlyOf('workPatterns', undefined)).toBeNull();
  });

  it('남은 기간은 오늘 포함, 마지막 날은 오늘까지', () => {
    expect(readOnlyDaysLeft('2027-01-31', '2027-01-29')).toBe(3);
    expect(readOnlyLabel('2027-01-31', '2027-01-29')).toBe('읽기 전용 · 3일 남음');
    expect(readOnlyLabel('2027-01-31', '2027-01-31')).toBe('읽기 전용 · 오늘까지');
  });

  it('읽기 전용 화면에서는 저장·추가(primary)를 숨기고 새로 고침·조회는 둔다', () => {
    const info = { module: 'attendance' as const, until: '2099-12-31' };
    const { host, unmount } = mount(
      <ReadOnlyCtx.Provider value={info}>
        <Actions primary={<button>저장</button>}><button>새로 고침</button></Actions>
        <Actions queryPrimary primary={<button>불러오기</button>} />
      </ReadOnlyCtx.Provider>,
    );
    expect([...host.querySelectorAll('button')].map((b) => b.textContent)).toEqual(['새로 고침', '불러오기']);
    unmount();
    const off = mount(<Actions primary={<button>저장</button>} />);
    expect(off.host.textContent).toBe('저장');
    off.unmount();
  });

  it('메뉴 표시와 화면 안내', () => {
    const { host, unmount } = mount(
      <>
        <ReadOnlyTag module="attendance" readOnlyModules={{ attendance: '2099-12-31' }} />
        <ReadOnlyTag module="payroll" readOnlyModules={{ attendance: '2099-12-31' }} />
        <ReadOnlyBanner info={{ module: 'attendance', until: '2099-12-31' }} />
      </>,
    );
    expect(host.querySelectorAll('.readonly-tag')).toHaveLength(1);
    expect(host.querySelector('.readonly-tag')!.textContent).toMatch(/^읽기 전용 · \d+일 남음$/);
    expect(host.querySelector('[aria-label="읽기 전용 안내"]')!.textContent).toContain('2099-12-31까지 조회·내려받기만');
    unmount();
  });
});

describe('민감정보 삭제 안내 띠 (#432)', () => {
  it('안내 중인 모듈과 지우는 날을 보이고, 없으면 그리지 않는다', () => {
    const { host, unmount } = mount(<SensitivePurgeBanner purges={{ payroll: '2027-02-08' }} />);
    const p = host.querySelector('[aria-label="민감정보 삭제 안내"]')!;
    expect(p.textContent).toContain('급여관리 2027-02-08에');
    expect(p.textContent).toContain('다시 구독');
    unmount();
    expect(mount(<SensitivePurgeBanner purges={{}} />).host.textContent).toBe('');
    expect(mount(<SensitivePurgeBanner />).host.textContent).toBe('');
  });
});

describe('모듈 해지 예정 안내 띠 (#429)', () => {
  it('종료 예정일·읽기 전용 기간·남은 할 일 건수를 보이고, 없으면 그리지 않는다', () => {
    const { host, unmount } = mount(<ModuleEndingBanner endings={[
      { moduleId: 'payroll', endsAt: '2027-01-31', readOnlyUntil: '2027-03-02',
        pending: [{ key: 'PAYROLL_OPEN_RUNS', label: '확정·지급 안 된 급여 차수', count: 1 }, { key: 'X', label: '빈 항목', count: 0 }] },
      { moduleId: 'attendance', endsAt: '2027-01-31', readOnlyUntil: null, pending: [] },
    ]} />);
    const box = host.querySelector('[aria-label="모듈 해지 예정 안내"]')!;
    expect(box.textContent).toContain('급여관리 해지 예정: 2027-01-31까지');
    expect(box.textContent).toContain('2027-03-02까지는 조회만');
    expect(box.textContent).toContain('확정·지급 안 된 급여 차수 1건');
    expect(box.textContent).not.toContain('빈 항목');
    expect(box.textContent).toContain('그 다음 날부터 메뉴가 꺼져요');
    unmount();
    expect(mount(<ModuleEndingBanner endings={[]} />).host.textContent).toBe('');
    expect(mount(<ModuleEndingBanner />).host.textContent).toBe('');
  });
});
