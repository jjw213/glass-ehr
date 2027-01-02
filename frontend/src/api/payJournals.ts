/**
 * 급·상여 전표 API(#515). 백엔드: PayJournalController(PAYROLL_CLOSE).
 * 기준: `/api/pay-journal-rules`(화면 payItems), 생성·검증·이력: `/api/pay-runs/{id}/journals`(화면 payRuns).
 * 계정과목·회계단위·거래처 코드는 고객사가 입력하는 회사 정책 값이다(법정 수치 아님).
 */
import { download, type DownloadedFile } from './employeeImport';
import { call } from './http';

/** PAY 지급·DEDUCT 공제·EMPLOYER 회사 부담·NET 실지급액. */
export type JournalKind = 'PAY' | 'DEDUCT' | 'EMPLOYER' | 'NET';
/** ENTER 법인 전체·SITE 사업장·COST 코스트센터. */
export type JournalUnit = 'ENTER' | 'SITE' | 'COST';

export const KIND_LABEL: Record<JournalKind, string> = { PAY: '지급', DEDUCT: '공제', EMPLOYER: '회사 부담', NET: '실지급액' };
/** 전표 줄 구분: 같은 계정으로 여러 구분이 합쳐지면 MIX. */
export type JournalLineKind = JournalKind | 'MIX';
export const LINE_KIND_LABEL: Record<JournalLineKind, string> = { ...KIND_LABEL, MIX: '여러 구분' };
/** 구분 기본 기준의 항목 코드: 따로 정한 기준이 없는 그 구분의 모든 항목에 쓴다. */
export const ANY_ITEM = '*';
/** INCLUDE 회사 부담분을 급여 전표에 함께 잡음(기본), EXCLUDE 공단 납부 때 따로 처리해 급여 전표에서 뺌. */
export type EmployerMode = 'INCLUDE' | 'EXCLUDE';
export const UNIT_LABEL: Record<JournalUnit, string> = { ENTER: '법인 전체', SITE: '사업장', COST: '코스트센터' };

export interface JournalRule {
  ruleId: number; kind: JournalKind; itemCode: string; debitAccount: string | null; debitName: string | null;
  creditAccount: string | null; creditName: string | null; unit: JournalUnit; effectiveFrom: string; effectiveTo: string | null;
}
export type JournalRuleSave = Omit<JournalRule, 'ruleId'>;
export interface JournalSetting { accountingUnit: string | null; vendorCode: string | null; employerMode?: EmployerMode | null }
export interface JournalOverview {
  rules: JournalRule[]; candidates: { kind: JournalKind; itemCode: string; itemName: string }[]; setting: JournalSetting;
}

export interface JournalLine {
  lineNo: number; side: 'D' | 'C'; accountCode: string; accountName: string | null; unitType: JournalUnit;
  unitCode: string | null; unitName: string | null; kind: JournalLineKind; itemCode: string; itemName: string | null; amount: number;
}
export interface JournalHead {
  runId: number; generation: number; confirmNo: number; status: 'GENERATED' | 'CANCELLED'; journalDate: string;
  accountingUnit: string | null; vendorCode: string | null; debitTotal: number; creditTotal: number; lineCount: number;
  reason: string | null; createdBy: string; createdAt: string; cancelledBy: string | null; cancelledAt: string | null;
  cancelReason: string | null;
}
export interface JournalView {
  confirmNo: number; payDate: string; setting: JournalSetting;
  draft: { lines: JournalLine[]; debitTotal: number; creditTotal: number; issues: { code: string; message: string }[] };
  history: JournalHead[]; activeLines: JournalLine[]; activeStale: boolean;
}

export interface PayJournalApi {
  overview(): Promise<JournalOverview>;
  create(req: JournalRuleSave): Promise<JournalRule>;
  update(id: number, req: JournalRuleSave): Promise<JournalRule>;
  remove(id: number): Promise<void>;
  saveSetting(req: JournalSetting): Promise<JournalSetting>;
  view(runId: number): Promise<JournalView>;
  generate(runId: number, reason: string | null): Promise<JournalHead>;
  cancel(runId: number, generation: number, reason: string): Promise<JournalHead>;
  export(runId: number, generation: number): Promise<DownloadedFile>;
}

const RULES = '/pay-journal-rules';

export const payJournalApi: PayJournalApi = {
  overview: () => call<JournalOverview>('GET', RULES),
  create: (req) => call<JournalRule>('POST', RULES, req),
  update: (id, req) => call<JournalRule>('PUT', `${RULES}/${id}`, req),
  remove: (id) => call<void>('DELETE', `${RULES}/${id}`),
  saveSetting: (req) => call<JournalSetting>('PUT', `${RULES}/setting`, req),
  view: (runId) => call<JournalView>('GET', `/pay-runs/${runId}/journals`),
  generate: (runId, reason) => call<JournalHead>('POST', `/pay-runs/${runId}/journals`, { reason }),
  cancel: (runId, generation, reason) => call<JournalHead>('POST', `/pay-runs/${runId}/journals/${generation}/cancel`, { reason }),
  export: (runId, generation) => download(`/pay-runs/${runId}/journals/${generation}/export`, `pay-journal-${runId}-${generation}.xlsx`),
};
