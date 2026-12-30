import { download, downloadPost, saveFile } from './employeeImport';
import { call } from './http';
import { insuranceLeaveApi, type InsuranceLeave, type LeaveStatus } from './insuranceLeave';
import { INSURANCE_LABEL, payEmpInfoApi, type Insurance, type InsuranceKind, type InsuranceStatus } from './payEmpInfo';

export interface Member {
  empId: number; empNo: string; empName: string; siteCode: string | null; siteName: string | null;
}
export interface OverviewRow {
  member: Member; deptId: number | null; deptName: string | null; insurance: InsuranceKind;
  status: InsuranceStatus | 'MISSING'; eventDate: string | null; leaveStatus: Exclude<LeaveStatus, 'CANCELLED'> | null;
}
interface Premium {
  month: string; runId: number; runSeq: number; runName: string; stage: 'CONFIRMED' | 'PAID';
  insurance: InsuranceKind; employee: number; employer: number; settlement: number;
}
export interface InsuranceDetail { qualifications: Insurance[]; leaves: InsuranceLeave[]; premiums: Premium[] }

const base = '/social-insurance/overview';
const mock = import.meta.env.VITE_API === 'mock';
export const overviewApi = {
  async list(date: string): Promise<OverviewRow[]> {
    if (!mock) return call('GET', base + '?date=' + date);
    const employees = await payEmpInfoApi.list(date, false);
    const groups = await Promise.all(employees.map(async (emp) => {
      const { qualifications, leaves } = await overviewApi.detail(emp.empId, date);
      return (Object.keys(INSURANCE_LABEL) as InsuranceKind[]).map((insurance): OverviewRow => {
        const q = qualifications.find((r) => r.insurance === insurance && r.eventDate <= date
          && r.effectiveFrom <= date && (!r.effectiveTo || r.effectiveTo >= date));
        const leave = leaves.find((r) => r.insurance === insurance && r.status !== 'CANCELLED'
          && r.startDate <= date && (!r.endDate || r.endDate >= date));
        return { member: { ...emp, siteCode: null, siteName: null }, deptId: null, deptName: null, insurance,
          status: q?.status ?? 'MISSING', eventDate: q?.eventDate ?? null,
          leaveStatus: leave && leave.status !== 'CANCELLED' ? leave.status : null };
      });
    }));
    return groups.flat();
  },
  async detail(empId: number, date: string): Promise<InsuranceDetail> {
    if (!mock) return call('GET', base + '/' + empId);
    return { qualifications: (await payEmpInfoApi.detail(empId, date)).insurances,
      leaves: await insuranceLeaveApi.byEmp(empId), premiums: [] };
  },
  async exportRows(date: string, rows: OverviewRow[]) {
    if (mock) throw new Error('내려받기는 서버 연결이 필요해요');
    saveFile(await downloadPost(base + '/export?date=' + date,
      rows.map(({ member, insurance }) => ({ empId: member.empId, insurance })), 'insurance.csv'));
  },
  async exportPremiums(empId: number) {
    saveFile(await download(base + '/' + empId + '/export', 'insurance-premiums.csv'));
  },
};
