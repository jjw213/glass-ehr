/**
 * 근로소득 간이지급명세서 검증·마감·재생성 API (#556). 백엔드: SimplePayStmtController(`/api/simple-pay-stmt/statements`),
 * 간이지급명세서 옵션 + 화면 simplePayStmt + PAYROLL_CLOSE. 법인은 세션에서만(요청에 넣지 않는다).
 * 주민번호 원문은 오지 않고 식별정보 상태(OK·MISSING·INVALID)만 온다. 명세서는 내부 검토용이다(제출 파일·공식 서식 미확보).
 * 바꾸는 요청에는 화면이 본 lockNo 를 보낸다. 다른 사람이 먼저 바꿨거나 마감했으면 서버가 409 로 거부한다.
 */
import { call } from './http';
import { ymLabel } from './withholdingReport';

export type StmtStatus = 'DRAFT' | 'VERIFIED' | 'CLOSED';
export type IdStatus = 'OK' | 'MISSING' | 'INVALID';
export type GapKind = 'DEEMED' | 'WHT_MISSING' | 'WHT_ONLY' | 'AMOUNT' | 'PERIOD' | 'WHT_DRAFT';
export type AckKind = 'WHT_MISSING' | 'WHT_ONLY' | 'AMOUNT' | 'PERIOD' | 'DUPLICATE';

export const ID_STATUS_LABEL: Record<IdStatus, string> = { OK: '확인', MISSING: '없음', INVALID: '형식 오류' };
export const GAP_LABEL: Record<GapKind, string> = {
  DEEMED: '지급 의제', WHT_MISSING: '원천세에 없음', WHT_ONLY: '원천세에만 있음', AMOUNT: '금액 차이', PERIOD: '지급월 차이',
  WHT_DRAFT: '원천세 미마감',
};

export interface StmtHeader {
  stmtId: number; submitterBizNo: string; incomeKind: string; periodFrom: string; periodTo: string; versionNo: number;
  parentId: number | null; status: StmtStatus; reason: string | null; diffNote: string | null; lockNo: number;
  createdBy: string; createdAt: string; verifiedBy: string | null; verifiedAt: string | null; closedBy: string | null; closedAt: string | null;
}
export interface Earner {
  empId: number; empNo: string | null; empName: string | null; idStatus: IdStatus; count: number; deemedCount: number;
  gross: number; nontax: number; taxable: number;
}
export interface StmtSum { count: number; empCount: number; deemedCount: number; gross: number; nontax: number; taxable: number }
export interface StmtCheck { level: 'ERROR' | 'REVIEW' | 'WARN'; code: string; message: string; runId: number | null; empId: number | null }
export interface StmtSrc {
  runId: number; confirmNo: number; empId: number; empNo: string | null; empName: string | null; siteCode: string | null;
  mapId: number | null; payMonth: string; payDate: string | null; paidDate: string | null; stmtMonth: string; deemed: boolean;
  gross: number; nontax: number; taxable: number; incomeTax: number | null; localTax: number | null;
}
export interface Gap {
  kind: GapKind; reason: string; runId: number; empId: number; empNo: string | null; empName: string | null; stmtMonth: string | null;
  whtPeriod: string | null; whtReportId: number | null; stmtGross: number; whtGross: number; amount: number; blocking: boolean;
  ackReason: string | null;
}
export interface Linked { runId: number; empId: number; empNo: string | null; empName: string | null; payMonth: string; paidDate: string | null; stmtMonth: string; gross: number }
export interface EarnerDiff {
  kind: 'ADDED' | 'REMOVED' | 'CHANGED'; empId: number; empNo: string | null; empName: string | null; beforeGross: number;
  afterGross: number; grossDiff: number; nontaxDiff: number; taxableDiff: number;
}
export interface Ack { ackId: number; diffKind: AckKind; runId: number; empId: number; reason: string; createdBy: string; createdAt: string }
export interface StmtDetail {
  stmt: StmtHeader; submitterName: string | null; deadline: string | null; earners: Earner[]; total: StmtSum; sources: StmtSrc[];
  gaps: Gap[]; linked: Linked[]; parentDiffs: EarnerDiff[]; liveDiffs: EarnerDiff[]; acks: Ack[]; checks: StmtCheck[];
  closable: boolean; latest: boolean; changedAfterClose: boolean;
}
export interface StmtUnit {
  submitterBizNo: string; submitterName: string | null; periodFrom: string; periodTo: string; deadline: string | null;
  liveCount: number; liveGross: number; latest: StmtHeader | null; versions: number; changedAfterClose: boolean;
}
export interface StmtCreate { submitterBizNo: string; period: string; reason: string }
export interface AckSave { diffKind: AckKind; runId: number; empId: number; reason: string }

export interface SimplePayStmtApi {
  units(period: string): Promise<StmtUnit[]>;
  detail(id: number): Promise<StmtDetail>;
  history(id: number): Promise<StmtHeader[]>;
  create(r: StmtCreate): Promise<StmtDetail>;
  refresh(id: number, lockNo: number): Promise<StmtDetail>;
  addAck(id: number, lockNo: number, a: AckSave): Promise<StmtDetail>;
  deleteAck(id: number, ackId: number, lockNo: number): Promise<StmtDetail>;
  verify(id: number, lockNo: number): Promise<StmtDetail>;
  close(id: number, lockNo: number): Promise<StmtDetail>;
}

const B = '/simple-pay-stmt/statements';

export const simplePayStmtApi: SimplePayStmtApi = {
  units: (period) => call('GET', `${B}?${new URLSearchParams({ period }).toString()}`),
  detail: (id) => call('GET', `${B}/${id}`),
  history: (id) => call('GET', `${B}/${id}/history`),
  create: (r) => call('POST', B, { ...r, reason: r.reason.trim() || null }),
  refresh: (id, lockNo) => call('POST', `${B}/${id}/refresh`, { lockNo }),
  addAck: (id, lockNo, a) => call('POST', `${B}/${id}/acks`, { lockNo, ...a, reason: a.reason.trim() }),
  deleteAck: (id, ackId, lockNo) => call('DELETE', `${B}/${id}/acks/${ackId}?lockNo=${lockNo}`),
  verify: (id, lockNo) => call('POST', `${B}/${id}/verify`, { lockNo }),
  close: (id, lockNo) => call('POST', `${B}/${id}/close`, { lockNo }),
};

export const stmtPeriodLabel = (h: Pick<StmtHeader, 'periodFrom' | 'periodTo'>) =>
  h.periodFrom === h.periodTo ? ymLabel(h.periodFrom) : `${ymLabel(h.periodFrom)} ~ ${ymLabel(h.periodTo)}`;
