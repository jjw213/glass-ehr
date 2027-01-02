/**
 * 연말정산 기준 관리·소득 대사 (#563). 백엔드: YearEndSettlementController `/api/year-end-settlement`.
 * 연말정산 하위 옵션 + 화면 yearEndSettlement + PAYROLL_CLOSE. 법인은 세션에서만(요청에 넣지 않는다).
 * 종(전)근무지 일괄 등록은 데이터 가져오기 공통 부품(importApiAt)을 쓴다.
 */
import { call } from './http';
import { importApiAt, type ImportApi } from './employeeImport';

/** 귀속연도 기본값: 연초(1~2월)에는 작년 귀속을 정산한다. */
export const defaultYear = (today: string) => {
  const y = Number(today.slice(0, 4));
  return Number(today.slice(5, 7)) <= 2 ? y - 1 : y;
};

export type DependentSource = 'LAST_YEAR' | 'HR_FAMILY';
export type PeriodBasis = 'HIRE_DATE';
export type SettleKind = 'CONTINUING' | 'RETIRED';
export type TargetStage = 'DRAFT' | 'EMP_CLOSED' | 'MGR_CLOSED' | 'CALCULATED' | 'CONFIRMED';

export const DEPENDENT_LABEL: Record<DependentSource, string> = { LAST_YEAR: '작년 정산', HR_FAMILY: '인사 가족사항' };
export const PERIOD_LABEL: Record<PeriodBasis, string> = { HIRE_DATE: '입사일' };
export const KIND_LABEL: Record<SettleKind, string> = { CONTINUING: '계속근무', RETIRED: '연도 중 퇴사' };
export const STAGE_LABEL: Record<TargetStage, string> = {
  DRAFT: '자료 입력 전', EMP_CLOSED: '본인 제출', MGR_CLOSED: '담당자 마감', CALCULATED: '계산', CONFIRMED: '확정',
};

export interface Edition { year: number; basisDate: string | null; available: boolean; message: string | null }
export interface SettingView { year: number; saved: boolean; dependentSource: DependentSource; periodBasis: PeriodBasis; edition: Edition }
export interface StageCount { stage: TargetStage; count: number }
export interface TargetSummary { total: number; active: number; excluded: number; continuing: number; retired: number; stages: StageCount[] }
export interface Target {
  targetId: number; year: number; empId: number; empNo: string; empName: string; settleKind: SettleKind;
  periodFrom: string; periodTo: string; stage: TargetStage; excluded: boolean; excludeReason: string | null;
}
export interface TargetList { year: number; summary: TargetSummary; targets: Target[] }
export interface GenerateResult { created: number; refreshed: number; unchanged: number; locked: number }

/** 금액은 원 단위 정수. count 는 기초 데이터 월 행 수 + 차수 사원 결과 수. */
export interface Amounts {
  taxable: number; nontax: number; incomeTax: number; localTax: number; npEmp: number; hiEmp: number; ltcEmp: number; eiEmp: number; count: number;
}
export interface SourceLine {
  source: string; runId: number | null; runSeq: number | null; runKind: string | null; stage: string | null; openingId: number | null;
  included: boolean; amounts: Amounts;
}
export interface MonthLine { month: string; included: Amounts; lines: SourceLine[] }
export interface SourceCheck { source: string; monthly: Amounts; yearTotal: Amounts; match: boolean }
export interface Issue { level: 'ERROR' | 'WARN'; code: string; month: string | null; runId: number | null; message: string }
export interface IncomeRow {
  targetId: number; empId: number; empNo: string; empName: string; settleKind: SettleKind; excluded: boolean;
  current: Amounts; prevWork: Amounts; errors: number; warnings: number; reconciled: boolean;
}
export interface IncomeList { year: number; total: number; reconciled: number; withErrors: number; rows: IncomeRow[] }
export interface PrevWork {
  prevId: number; year: number; empId: number; empNo: string; empName: string; companyName: string; bizNo: string;
  periodFrom: string; periodTo: string; evidenceNo: string; totalPay: number; taxable: number; nontax: number;
  incomeTax: number; localTax: number; npEmp: number; hiEmp: number; ltcEmp: number; eiEmp: number; inputSource: string;
}
export interface IncomeDetail {
  year: number; empId: number; empNo: string; empName: string; target: Target | null; months: MonthLine[]; checks: SourceCheck[];
  current: Amounts; yearTotal: Amounts; reconciled: boolean; issues: Issue[]; prevWorks: PrevWork[]; prevWorkSum: Amounts;
}
export interface PrevWorkSave {
  empNo: string; year: number; companyName: string; bizNo: string; periodFrom: string; periodTo: string; evidenceNo: string;
  totalPay: number; taxable: number; nontax: number; incomeTax: number; localTax: number; npEmp: number; hiEmp: number; ltcEmp: number; eiEmp: number;
}

export interface YearEndSettlementApi {
  setting(year: number): Promise<SettingView>;
  saveSetting(year: number, s: { dependentSource: DependentSource; periodBasis: PeriodBasis }): Promise<SettingView>;
  targets(year: number): Promise<TargetList>;
  generate(year: number): Promise<GenerateResult>;
  exclusion(targetId: number, excluded: boolean, reason: string): Promise<Target>;
  income(year: number): Promise<IncomeList>;
  incomeDetail(year: number, empId: number): Promise<IncomeDetail>;
  prevWorks(year: number): Promise<PrevWork[]>;
  addPrevWork(p: PrevWorkSave): Promise<PrevWork>;
  deletePrevWork(prevId: number): Promise<void>;
  imports: ImportApi;
}

const B = '/year-end-settlement';

export const yearEndSettlementApi: YearEndSettlementApi = {
  setting: (year) => call('GET', `${B}/${year}/setting`),
  saveSetting: (year, s) => call('PUT', `${B}/${year}/setting`, s),
  targets: (year) => call('GET', `${B}/${year}/targets`),
  generate: (year) => call('POST', `${B}/${year}/targets/generate`),
  exclusion: (targetId, excluded, reason) => call('PUT', `${B}/targets/${targetId}/exclusion`, { excluded, reason: reason.trim() || null }),
  income: (year) => call('GET', `${B}/${year}/income`),
  incomeDetail: (year, empId) => call('GET', `${B}/${year}/income/${empId}`),
  prevWorks: (year) => call('GET', `${B}/${year}/prev-works`),
  addPrevWork: (p) => call('POST', `${B}/prev-works`, p),
  deletePrevWork: (prevId) => call('DELETE', `${B}/prev-works/${prevId}`),
  imports: importApiAt(`${B}/prev-works/import`, 'ye-prev-work-import-template.csv'),
};

/** 소득 합계(과세+비과세). */
export const grossOf = (a: Amounts) => a.taxable + a.nontax;
