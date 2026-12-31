import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';
import type { LeaveInsurance } from './insuranceLeave';

export const REPORT_TYPES = { HIRE: '취득', RETIREMENT: '상실', LEAVE: '휴직', RETURN: '복직', WAGE: '보수 변경', BASE: '신고 기준 금액 변경' };
export const REPORT_STATES = { PENDING: '대기', MISSING: '정보 미비', DONE: '완료', EXCLUDED: '제외' };
export interface Review {
  key: { empId: number; kind: keyof typeof REPORT_TYPES; sourceId: number; insurance: LeaveInsurance };
  reportCase?: string | null; employeeCount?: number | null;
  status: keyof typeof REPORT_STATES; reportDate: string | null; receipt: string | null;
}
export interface ReportItem extends Review {
  choices?: Record<string, string>; target?: string | null; required?: string | null; base?: number | null;
  empNo: string; empName: string; site: string; siteName: string | null; occurred: string;
  amount: number | null; unit: 'ANNUAL' | 'MONTHLY' | 'DAILY' | 'HOURLY' | 'BASE' | null;
  qualification: 'ACQUIRED' | 'LOST' | 'EXEMPT' | null; missing: string | null; deadline: string | null;
}
export interface ReportsApi {
  list(): Promise<ReportItem[]>;
  save(review: Review): Promise<void>;
  export(filters: URLSearchParams): Promise<DownloadedFile>;
}
const path = '/social-insurance/reports';
export const reportsApi: ReportsApi = {
  list: () => call('GET', path),
  save: (review) => call('PUT', path, review),
  export: (filters) => download(`${path}/export?${filters}`, 'insurance-review.csv'),
};
