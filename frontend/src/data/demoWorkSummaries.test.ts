import { describe, expect, it } from 'vitest';
import { createMockAttendanceCloseApi } from '../api/attendanceClose';
import { demoWorkSummaries } from './demoWorkSummaries';

describe('올해 근태 마감 시연 데이터', () => {
  const today = '2026-12-14';

  it('예시사원 32명의 기간 내 집계를 만들고 미래와 입사 전 기록은 제외한다', () => {
    const year = demoWorkSummaries('2026-01-01', '2026-12-31', today);
    const december = demoWorkSummaries('2026-12-01', '2026-12-31', today);
    expect(year).toHaveLength(32);
    expect(year[0].totals.workedMinutes).toBeGreaterThan(0);
    expect(year[0].days.filter((day) => day.date >= '2026-12-01')).toEqual(december[0].days);
    expect(year[31].days[0].date).toBe('2026-09-01');
    expect(year[31].days.at(-1)?.date).toBe(today);
  });

  it('선택한 달을 마감하고 같은 사원과 근로시간을 확정본에 보여 준다', async () => {
    const api = createMockAttendanceCloseApi({ demoToday: today });
    await api.advance('2026-11', 'OPEN');
    await api.advance('2026-11', 'REVIEW');
    const { employees } = await api.confirmed('2026-11');
    expect(employees).toHaveLength(32);
    const month = demoWorkSummaries('2026-11-01', '2026-11-30', today);
    expect(employees[0].recognizedMinutes).toBe(month[0].totals.workedMinutes);
    expect((await api.closeView('2026-12')).closes).toEqual([]);
  });
});
