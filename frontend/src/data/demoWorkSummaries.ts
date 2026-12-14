import type { SummaryDay, SummaryTotals } from '../api/dailySummaries';
import { DEMO_DEPTS, DEMO_EMPLOYEES } from './org';

export const demoSummaryDepartments = DEMO_DEPTS.map(({ deptId, hist }) => ({
  deptId, name: hist[0].name, parentId: hist[0].parentDeptId,
}));

export function demoWorkSummaries(from: string, to: string, today: string) {
  const yearStart = `${today.slice(0, 4)}-01-01`;
  const dates: Date[] = [];
  const last = to < today ? to : today;
  for (const day = new Date(`${from > yearStart ? from : yearStart}T00:00:00Z`); day.toISOString().slice(0, 10) <= last; day.setUTCDate(day.getUTCDate() + 1)) {
    dates.push(new Date(day));
  }
  return DEMO_EMPLOYEES.filter((emp) => emp.hireDate <= to && (!emp.retireDate || emp.retireDate >= from)).map((emp) => {
    const days: SummaryDay[] = [];
    const totals: SummaryTotals = { contractMinutes: 0, workedMinutes: 0, overtimeMinutes: 0, nightMinutes: 0, holidayMinutes: 0, days: 0 };
    for (const day of dates) {
      const date = day.toISOString().slice(0, 10);
      if (date < emp.hireDate || (emp.retireDate && date > emp.retireDate)) continue;
      const weekday = day.getUTCDay();
      const contractMinutes = weekday === 0 || weekday === 6 ? 0 : emp.employmentTypeCode === 'PART_TIME' ? 240 : 480;
      // 같은 사원·날짜의 시연 데이터는 새로 고치거나 범위를 바꿔도 같다.
      const sample = ((Math.imul(emp.empId + day.getTime() / 86400000, 2654435761) >>> 0) % 100);
      const overtimeMinutes = contractMinutes === 480 && sample >= 86 ? 30 + 15 * (sample % 5) : 0;
      const workedMinutes = contractMinutes === 0 || sample < 3 ? 0 : contractMinutes + overtimeMinutes - (sample < 9 ? 15 : 0);
      days.push({ date, dayKind: weekday === 0 ? 'HOLIDAY' : weekday === 6 ? 'OFFDAY' : 'WORKDAY', contractMinutes,
        workedMinutes, overtimeMinutes, nightMinutes: 0, holidayMinutes: 0, leaveKind: null, issues: null, calculatedAt: `${today}T00:00:00` });
      totals.days++;
      totals.contractMinutes += contractMinutes;
      totals.workedMinutes += workedMinutes;
      totals.overtimeMinutes += overtimeMinutes;
    }
    const deptName = demoSummaryDepartments.find((d) => d.deptId === emp.currentDeptId)?.name ?? null;
    return { empId: emp.empId, empNo: emp.empNo, name: emp.name, deptName, deptId: emp.currentDeptId, days, totals };
  });
}
