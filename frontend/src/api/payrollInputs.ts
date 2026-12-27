/**
 * 급여 입력 원장 API (#216 서버, #302 화면). 백엔드: PayrollInputController(`/api/payroll-inputs`, PAYROLL_CLOSE),
 * 단계는 WorkPeriodController(`/api/work-periods/{kind}/{month}`). 법인은 세션의 현재 법인(요청에 넣지 않는다).
 * 법령 수치 없음 — 원장은 근태 마감·수기 입력 값을 모아 둘 뿐이고, 계산은 급여 계산이 한다.
 */
import { call } from './http';
import { ApiError } from './types';
import { httpEmployeeApi, type EmployeeSummary } from './employees';
import { importApiAt, type ImportApi } from './employeeImport';

/** 원장 행 출처(서버 PayrollInputSource). 수기 행의 sourceRef 는 원래 귀속월(YYYYMM) — 귀속월과 다르면 소급 조정. */
export type InputSource = 'ATTENDANCE' | 'COMP_LEAVE' | 'REQUEST' | 'WELFARE' | 'MANUAL' | 'FILE';
export type InputStatus = 'ACTIVE' | 'CANCELLED';

/**
 * payMonth 는 YYYYMM. 금액 항목이면 amount(원), 수량 항목이면 quantity + unit.
 * quantityDen 은 수량 분모(#426 V141, 기본 1): 연차 일수는 분수라 수량 = quantity ÷ quantityDen. 옛 응답은 없음(= 1).
 */
export interface PayrollInputRow {
  inputId: number; empId: number; payMonth: string; itemCode: string; amount: number | null; quantity: number | null;
  quantityDen?: number; unit: string | null; sourceType: InputSource; sourceRef: string; reason: string | null; status: InputStatus;
  createdBy: string; createdAt: string | null; cancelledBy: string | null; cancelledAt: string | null; cancelReason: string | null;
}

/**
 * originalMonth 가 있으면 그 달에 대한 소급 조정(귀속월보다 앞). value 는 항목 단위 정수(금액이면 원).
 * valueDen 은 일(DAY) 항목의 분수 분모(#426, 예: 1.5일 = value 3, valueDen 2). 정수 값이면 보내지 않는다.
 */
export interface ManualRequest {
  empId: number; payMonth: string; itemCode: string; value: number; originalMonth: string | null; reason: string; valueDen?: number;
}

/** outcomes 키: INSERTED·REPLACED·UNCHANGED·CANCELLED·NOTHING(0건이면 키가 없다). skippedPosted = 다른 귀속월에 이미 들어간 건. */
export interface CollectResult { month: string; asOf: string; outcomes: Partial<Record<string, number>>; skippedPosted: number }
/** 연차 미사용 일수 반영 결과(#426). promotionExempt = 근로기준법 제61조 촉진 완료로 넣지 않은 소멸 건. */
export interface AnnualLeaveCollectResult extends CollectResult { promotionExempt: number }

export type PeriodKind = 'ATTENDANCE_MONTH' | 'PAYROLL_MONTH';
/** locked = 그 단계부터 바꿀 수 없음(급여는 CONFIRMED 이상, 근태는 CLOSED). */
export interface PeriodView {
  kind: PeriodKind; kindLabel: string; month: string; stage: string; stages: string[]; locked: boolean;
  /** 급여 월만: 그 달 근태 연계 여부(#430: 근태 종료일이 속한 달까지 true, 그 뒤 false). 근태 월·옛 응답은 없음. */
  attendanceLinked?: boolean | null;
}

/**
 * 시스템 수량 항목(서버 PayrollInputItem 과 같은 목록·단위). unit 이 null 이면 금액(원) 항목.
 * 금액 항목은 급여항목 관리(#297, `/api/pay-items`)의 지급·공제 항목을 화면이 더한다.
 */
export interface InputItem { code: string; label: string; unit: string | null }
export const INPUT_ITEMS: InputItem[] = [
  { code: 'OVERTIME_MIN', label: '연장근로', unit: 'MINUTE' },
  { code: 'NIGHT_MIN', label: '야간근로', unit: 'MINUTE' },
  { code: 'HOLIDAY_MIN', label: '휴일근로(8시간 이내)', unit: 'MINUTE' },
  { code: 'HOLIDAY_EXCESS_MIN', label: '휴일근로(8시간 초과)', unit: 'MINUTE' },
  { code: 'COMP_LEAVE_EXPIRED_MIN', label: '보상휴가 기한 경과 미사용', unit: 'MINUTE' },
  { code: 'ANNUAL_LEAVE_UNUSED_DAY', label: '연차 미사용', unit: 'DAY' },
  // 4대보험 정산 금액(#418): 근로자 공제에 더한다. 환급은 음수.
  { code: 'NATIONAL_PENSION_SETTLE', label: '국민연금 정산', unit: null },
  { code: 'HEALTH_SETTLE', label: '건강보험 정산', unit: null },
  { code: 'LONG_TERM_CARE_SETTLE', label: '장기요양보험 정산', unit: null },
  { code: 'EMPLOYMENT_SETTLE', label: '고용보험 정산', unit: null },
];
export const itemLabel = (code: string) => INPUT_ITEMS.find((i) => i.code === code)?.label ?? code;
export const UNIT_LABEL: Record<string, string> = { MINUTE: '분', DAY: '일', COUNT: '건' };

/** 화면의 출처 구분. 수기 중 원래 월이 귀속월과 다르면 소급 조정. */
export type SourceKind = 'ATTENDANCE' | 'MANUAL' | 'RETRO' | 'COMP_LEAVE' | 'OTHER';
export const SOURCE_LABEL: Record<SourceKind, string> = {
  ATTENDANCE: '근태 마감 자동', MANUAL: '수기', RETRO: '소급 조정', COMP_LEAVE: '보상휴가 기한 경과', OTHER: '기타',
};
export function sourceKind(r: Pick<PayrollInputRow, 'sourceType' | 'sourceRef' | 'payMonth'>): SourceKind {
  if (r.sourceType === 'MANUAL') return r.sourceRef !== r.payMonth ? 'RETRO' : 'MANUAL';
  if (r.sourceType === 'ATTENDANCE' || r.sourceType === 'COMP_LEAVE') return r.sourceType;
  return 'OTHER';
}
/** 'YYYYMM' → 'YYYY-MM' */
export const dashMonth = (m: string) => (m.length === 6 ? `${m.slice(0, 4)}-${m.slice(4)}` : m);

export const STAGE_LABEL: Record<string, string> = {
  INPUT: '입력', CALCULATED: '계산', CONFIRMED: '확정', PAID: '지급', OPEN: '진행', REVIEW: '검토', CLOSED: '마감',
};

/** 행 값 표시: 금액은 원, 수량은 단위. 분수 수량(연차 일수)은 소수 넷째 자리까지 보여 준다(표시만, 계산은 서버가 분수로). */
export function valueText(r: Pick<PayrollInputRow, 'amount' | 'quantity' | 'unit' | 'quantityDen'>) {
  if (r.amount != null) return `${r.amount.toLocaleString('ko-KR')}원`;
  const q = (r.quantity ?? 0) / (r.quantityDen && r.quantityDen > 1 ? r.quantityDen : 1);
  return `${q.toLocaleString('ko-KR', { maximumFractionDigits: 4 })}${r.unit ? UNIT_LABEL[r.unit] ?? r.unit : ''}`;
}

/** 소수(넷째 자리까지) 또는 분수(a/b) 일수 → 분자·분모. 형식이 맞지 않으면 null. */
export function parseDays(raw: string): { value: number; den: number } | null {
  const frac = /^(-?\d+)\/(\d+)$/.exec(raw);
  if (frac) {
    const den = Number(frac[2]);
    return den > 0 ? { value: Number(frac[1]), den } : null;
  }
  const dec = /^(-?)(\d+)(?:\.(\d{1,4}))?$/.exec(raw);
  if (!dec) return null;
  const decimals = dec[3] ?? '';
  return { value: Number(`${dec[1]}${dec[2]}${decimals}`), den: 10 ** decimals.length };
}

export const REASON_MAX = 500;

/** 수기 입력 창 값. 금액·수량은 입력 문자열 그대로(하나만 채운다). */
export interface ManualForm { empId: string; itemCode: string; retro: boolean; originalMonth: string; amount: string; quantity: string; reason: string }

/**
 * 수기 입력 검사(서버 PayrollInputService·Writer 와 같은 기준). 금액과 수량 중 하나만, 항목 단위에 맞는 칸, 정수,
 * 음수는 소급 조정만, 소급 원래 월은 귀속월보다 앞, 근거 필수(500자). 통과하면 요청, 아니면 오류 문구.
 */
export function validateManual(f: ManualForm, payMonth: string, items: InputItem[] = INPUT_ITEMS): ManualRequest | string {
  const empId = Number(f.empId);
  if (!f.empId.trim() || !Number.isInteger(empId) || empId <= 0) return '사원을 골라 주세요';
  const item = items.find((i) => i.code === f.itemCode);
  if (!item) return '항목을 골라 주세요';
  const amount = f.amount.trim(), quantity = f.quantity.trim();
  if ((amount === '') === (quantity === '')) return '금액과 수량 중 하나만 입력해 주세요';
  if (item.unit == null && quantity !== '') return `${item.label}은 금액(원)으로 입력해요`;
  if (item.unit != null && amount !== '') return `${item.label}은 수량(${UNIT_LABEL[item.unit] ?? item.unit})으로 입력해요`;
  const raw = amount || quantity;
  let value: number;
  let valueDen: number | undefined;
  if (item.unit === 'DAY') {
    // #426: 연차 일수는 반일·회계연도 비례분이 있어 소수(1.5)나 분수(11/6)로 받는다.
    const d = parseDays(raw);
    if (!d) return '일수는 정수, 소수(넷째 자리까지) 또는 분수(예: 11/6)로 입력해 주세요';
    if (!Number.isSafeInteger(d.value) || d.den > 1_000_000_000) return '값이 너무 커요';
    value = d.value;
    if (d.den !== 1) valueDen = d.den;
  } else {
    if (!/^-?\d+$/.test(raw)) return '값은 정수로 입력해 주세요';
    value = Number(raw);
  }
  if (!Number.isSafeInteger(value)) return '값이 너무 커요';
  if (value === 0) return '0은 넣을 수 없어요. 잘못 들어간 행은 취소해 주세요';
  let originalMonth: string | null = null;
  if (f.retro) {
    if (!/^\d{4}-\d{2}$/.test(f.originalMonth)) return '소급 조정할 원래 월을 골라 주세요';
    if (f.originalMonth >= payMonth) return '소급 조정의 원래 월은 귀속월보다 앞이어야 해요';
    originalMonth = f.originalMonth;
  } else if (value < 0 && !item.code.endsWith('_SETTLE')) {
    // 4대보험 정산(#418)은 환급이 그 달 공제에서 빠질 수 있어 음수를 받는다(서버 PayrollInputItem.settledInsurance).
    return '음수 값은 앞 달 소급 조정에서만 넣을 수 있어요';
  }
  const reason = f.reason.trim();
  if (!reason) return '근거를 적어 주세요';
  if (reason.length > REASON_MAX) return `근거는 ${REASON_MAX}자까지 적을 수 있어요`;
  return valueDen ? { empId, payMonth, itemCode: item.code, value, originalMonth, reason, valueDen }
    : { empId, payMonth, itemCode: item.code, value, originalMonth, reason };
}

export interface PayrollInputApi {
  list(month: string, includeCancelled: boolean): Promise<PayrollInputRow[]>;
  manual(req: ManualRequest): Promise<PayrollInputRow>;
  cancel(inputId: number, reason: string): Promise<PayrollInputRow>;
  collectCompLeave(month: string): Promise<CollectResult>;
  /** 소멸 연차(제61조 촉진 완료분 제외)·퇴직 잔여 연차 일수 반영(#426). */
  collectAnnualLeave(month: string): Promise<AnnualLeaveCollectResult>;
  period(kind: PeriodKind, month: string): Promise<PeriodView>;
  /** 이름 표시·사원 고르기용. 사원 조회 권한이 없으면 실패할 수 있다(화면은 사원 ID 로 대신 보여 준다). */
  employees(): Promise<EmployeeSummary[]>;
  /** 원장 일괄 업로드(2026-12-27, 출처 파일). 없으면 화면이 업로드 버튼을 숨긴다(데모). */
  imports?: ImportApi;
}

export const httpPayrollInputApi: PayrollInputApi = {
  list: (month, includeCancelled) => call('GET', `/payroll-inputs/${month}?includeCancelled=${includeCancelled}`),
  manual: (req) => call('POST', '/payroll-inputs', req),
  cancel: (inputId, reason) => call('POST', `/payroll-inputs/${inputId}/cancel`, { reason }),
  collectCompLeave: (month) => call('POST', `/payroll-inputs/${month}/comp-leave-expired`),
  collectAnnualLeave: (month) => call('POST', `/payroll-inputs/${month}/annual-leave-unused`),
  // 급여 월 단계는 급여 모듈 API(#287: 근태를 구독하지 않은 고객사도 403 없이), 근태 월은 작업 흐름 API(근태 모듈)
  period: (kind, month) => call('GET', kind === 'PAYROLL_MONTH' ? `/payroll-inputs/${month}/period` : `/work-periods/${kind}/${month}`),
  employees: () => httpEmployeeApi.list(true),
  imports: importApiAt('/payroll-inputs/import', 'payroll-input-import-template.csv'),
};

/** 데모·테스트용. 가짜 사원(2099년)과 근태 마감 자동 행 두 건으로 시작한다. */
export function createMockPayrollInputApi(opts: { payrollStage?: string; attendanceStage?: string } = {}): PayrollInputApi {
  let seq = 3;
  const payrollStages = ['INPUT', 'CALCULATED', 'CONFIRMED', 'PAID'];
  const stage = opts.payrollStage ?? 'INPUT';
  const row = (p: Partial<PayrollInputRow>): PayrollInputRow => ({
    inputId: 0, empId: 1, payMonth: '209903', itemCode: 'OVERTIME_MIN', amount: null, quantity: 0, unit: 'MINUTE',
    sourceType: 'ATTENDANCE', sourceRef: '209903', reason: null, status: 'ACTIVE', createdBy: 'system', createdAt: '2099-04-03T09:00:00',
    cancelledBy: null, cancelledAt: null, cancelReason: null, ...p,
  });
  const rows: PayrollInputRow[] = [
    row({ inputId: 1, empId: 1, itemCode: 'OVERTIME_MIN', quantity: 180 }),
    row({ inputId: 2, empId: 2, itemCode: 'NIGHT_MIN', quantity: 60 }),
  ];
  const locked = () => payrollStages.indexOf(stage) >= 2;
  const ym = (m: string) => m.replace('-', '');
  return {
    async list(month, includeCancelled) {
      return structuredClone(rows.filter((r) => r.payMonth === ym(month) && (includeCancelled || r.status === 'ACTIVE')));
    },
    async manual(req) {
      if (locked()) throw new ApiError(409, '급여 월이 마감되어 바꿀 수 없어요. 마감 후 수정 요청을 내 주세요');
      const ref = ym(req.originalMonth ?? req.payMonth);
      rows.filter((r) => r.status === 'ACTIVE' && r.empId === req.empId && r.payMonth === ym(req.payMonth) && r.sourceType === 'MANUAL'
        && r.sourceRef === ref && r.itemCode === req.itemCode).forEach((r) => { r.status = 'CANCELLED'; r.cancelReason = '같은 출처 새 값으로 교체'; });
      const item = INPUT_ITEMS.find((i) => i.code === req.itemCode);
      const r = row({
        inputId: seq++, empId: req.empId, payMonth: ym(req.payMonth), itemCode: req.itemCode,
        amount: item?.unit == null ? req.value : null, quantity: item?.unit == null ? null : req.value, unit: item?.unit ?? null,
        quantityDen: req.valueDen ?? 1, sourceType: 'MANUAL', sourceRef: ref, reason: req.reason, createdBy: 'demo',
      });
      rows.push(r);
      return structuredClone(r);
    },
    async cancel(inputId, reason) {
      if (locked()) throw new ApiError(409, '급여 월이 마감되어 바꿀 수 없어요. 마감 후 수정 요청을 내 주세요');
      const r = rows.find((x) => x.inputId === inputId);
      if (!r) throw new ApiError(404, '취소할 행을 찾을 수 없어요');
      if (r.status === 'CANCELLED') throw new ApiError(409, '이미 취소된 행이에요');
      Object.assign(r, { status: 'CANCELLED', cancelReason: reason, cancelledBy: 'demo', cancelledAt: '2099-04-05T10:00:00' });
      return structuredClone(r);
    },
    async collectCompLeave(month) {
      return { month, asOf: `${month}-28`, outcomes: {}, skippedPosted: 0 };
    },
    async collectAnnualLeave(month) {
      return { month, asOf: `${month}-28`, outcomes: {}, skippedPosted: 0, promotionExempt: 0 };
    },
    async period(kind, month) {
      if (kind === 'PAYROLL_MONTH') {
        return { kind, kindLabel: '급여 월', month, stage, stages: payrollStages, locked: locked() };
      }
      const a = opts.attendanceStage ?? 'CLOSED';
      return { kind, kindLabel: '근태 월', month, stage: a, stages: ['OPEN', 'REVIEW', 'CLOSED'], locked: a === 'CLOSED' };
    },
    async employees() {
      return [
        { empId: 1, empNo: 'E0001', name: '가짜사원A', currentDeptId: null, jobGradeCode: null, jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2099-01-01', retireDate: null },
        { empId: 2, empNo: 'E0002', name: '가짜사원B', currentDeptId: null, jobGradeCode: null, jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2099-01-01', retireDate: null },
      ];
    },
  };
}

export const payrollInputApi: PayrollInputApi = import.meta.env.VITE_API === 'mock' ? createMockPayrollInputApi() : httpPayrollInputApi;
