import { call } from './http';
import { EMPTY_TARGET_RULE, type TargetRule } from './targetRules';
import { seoulToday } from '../lib/orgTree';
import { registerMockFormRequest } from './overtime';

/**
 * 신청서 양식 빌더 API(#217 서버, #218 화면, docs/common-parts-design.md 4장).
 * 칸 정의·검증 규칙은 서버 `FormSchema` 와 같다. 화면 검증은 안내용이고 서버가 저장된 버전으로 다시 검증한다(4.2).
 */

/**
 * 칸 종류(4.1). FILE 은 파일 저장소가 연결되기 전이라 서버가 거부해 화면에서 고를 수 없게 한다.
 * APPROVER_CHECK 는 신청자가 아니라 지금 차례 결재자만 체크하는 확인 칸이다(#294, 예: 비과세 요건 확인). 신청 화면에는 그리지 않는다.
 */
export type FieldType = 'TEXT' | 'TEXTAREA' | 'NUMBER' | 'MONEY' | 'DATE' | 'DATE_RANGE' | 'TIME_RANGE' | 'SELECT' | 'CHECKBOX' | 'EMPLOYEE' | 'APPROVER_CHECK';

export const FIELD_TYPE_LABEL: Record<FieldType, string> = {
  TEXT: '한 줄 글', TEXTAREA: '여러 줄 글', NUMBER: '숫자', MONEY: '금액(원)', DATE: '날짜', DATE_RANGE: '기간',
  TIME_RANGE: '시간대', SELECT: '선택', CHECKBOX: '체크', EMPLOYEE: '사원', APPROVER_CHECK: '결재자 확인',
};
export const FIELD_TYPES = Object.keys(FIELD_TYPE_LABEL) as FieldType[];

export interface FormOption { value: string; label: string }
export interface FormCondition { field: string; op: 'IN' | 'NOT_IN'; values: string[] }

export interface FormField {
  key: string; label: string; type: FieldType; required: boolean;
  min: number | null; max: number | null; maxLength: number | null;
  options: FormOption[] | null; codeGroup: string | null;
  showIf: FormCondition[] | null; requiredIf: FormCondition[] | null;
}

export type LinkType = 'NONE' | 'PAYROLL' | 'PAY_ACCOUNT' | 'PAY_WITHHOLDING';

/**
 * 급여 연계 설정(#298, 서버 FormPayrollLink.Rule). 최종 승인되면 급여 입력 원장에 출처 = 신청서로 지급 한 줄을 쌓는다.
 * 급여항목은 itemCode(고정) 또는 itemField + itemMap(칸 값 → 항목 코드) 중 하나. 과세 처리는 급여항목을 따른다.
 * 사내 복리후생 운영 설정이며 법정 기준값이 아니다.
 */
export type PayDirection = 'PAY' | 'DEDUCT';
export type AmountSource = 'FIELD' | 'FIXED' | 'FORMULA';
export type MonthRule = 'APPROVAL_MONTH' | 'NEXT_MONTH' | 'FIELD';
export const AMOUNT_SOURCE_LABEL: Record<AmountSource, string> = { FIELD: '양식 금액 칸', FIXED: '고정 금액', FORMULA: '계산식' };
export const MONTH_RULE_LABEL: Record<MonthRule, string> = { APPROVAL_MONTH: '승인한 달 급여', NEXT_MONTH: '승인한 다음 달 급여', FIELD: '날짜 칸이 가리키는 달 급여' };
export interface PayrollLinkRule {
  direction: PayDirection; itemCode: string | null; itemField: string | null; itemMap: Record<string, string> | null;
  amountSource: AmountSource; amountField: string | null; fixedAmount: number | null; formula: string | null;
  monthRule: MonthRule; monthField: string | null;
}
/** 급여 연계에서 고를 급여항목(오늘 적용 버전). taxType NONTAX = 비과세. */
export interface PayItemOption { itemCode: string; itemName: string; itemKind: PayDirection; taxType: string }
/** 계산식에서 양식 칸을 부르는 변수(서버 FormulaVariable.FORM_PREFIX). */
export const formVariable = (fieldKey: string) => `FORM_${fieldKey.toUpperCase()}`;

/** 비과세 항목으로 가는데 필수 결재자 확인 칸이 없으면 안내(서버도 같은 조건으로 게시를 막는다). */
export function payrollLinkWarning(rule: PayrollLinkRule | null, fields: FormField[], items: PayItemOption[]): string | null {
  if (!rule) return null;
  if (rule.direction === 'DEDUCT') return '급여 계산에서 공제 연계를 아직 지원하지 않아요';
  const codes = new Set([rule.itemCode, ...Object.values(rule.itemMap ?? {})].filter((c): c is string => !!c));
  const nonTax = items.filter((i) => codes.has(i.itemCode) && i.taxType === 'NONTAX');
  if (!nonTax.length || fields.some((f) => f.type === 'APPROVER_CHECK' && f.required)) return null;
  return `비과세 급여항목(${nonTax.map((i) => i.itemName).join(', ')})으로 가는 양식은 승인자가 비과세 요건을 확인하도록 필수 '결재자 확인' 칸을 넣어 주세요`;
}

export interface VersionView {
  versionId: number; versionNo: number; effectiveFrom: string; fields: FormField[]; linkType: LinkType;
  createdBy: string; createdAt: string; payrollLink?: PayrollLinkRule | null;
}

/** 양식 관리 화면의 신청서 한 건(승인 후 취소용, #298). */
export interface ManagedRequest {
  requestId: number; empId: number; title: string; status: FormRequestStatus; submittedAt: string; decidedAt: string | null;
  cancelledBy: string | null; cancelledAt: string | null; cancelReason: string | null;
}

/**
 * 양식별 신청 한도(#294, 서버 FormLimit.Rule). 사내 복리후생 규정 값이며 법정 기준값이 아니다.
 * 기간은 신청일 기준. perField 를 두면 사원 + 그 칸 값(예: 자녀 이름)마다 따로 센다. 진행 중·승인 건만 센다(반려·회수 제외).
 */
export type LimitPeriod = 'YEAR' | 'HALF' | 'MONTH' | 'TENURE';
export const LIMIT_PERIOD_LABEL: Record<LimitPeriod, string> = { YEAR: '연', HALF: '반기', MONTH: '월', TENURE: '재직 중 전체' };
export interface FormLimitRule { period: LimitPeriod; maxCount: number | null; maxAmount: number | null; amountField: string | null; perField: string | null }
/** 이번 기간 사용량. perValue = 기준 칸 값(사원별이면 null). remaining* = 그 한도가 없으면 null. */
export interface FormLimitUsage { perValue: string | null; count: number; amount: number; remainingCount: number | null; remainingAmount: number | null }

/** 결재자 확인 칸 기록. 마지막으로 바꾼 결재자·시각. */
export interface CheckMark { checked: boolean; empId: number; at: string }

export interface FormView {
  formId: number; formKey: string; requestType: string; name: string; target: TargetRule | null; use: boolean;
  currentVersion: VersionView | null; limit: FormLimitRule | null;
}

export interface AvailableForm {
  formId: number; name: string; requestType: string; versionId: number; versionNo: number; fields: FormField[];
  limit: FormLimitRule | null; usages: FormLimitUsage[];
}

/** CANCELLED = 승인 후 취소(#298). */
export type FormRequestStatus = 'IN_PROGRESS' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN' | 'CANCELLED';

export interface FormRequestSummary { requestId: number; formId: number; title: string; status: FormRequestStatus; submittedAt: string; decidedAt: string | null }

/** 신청서 상세. fields 는 제출 당시 버전의 칸이다(4.5). 결재함 상세의 requestDetail 도 이 모양이다. */
export interface FormRequestDetail {
  requestId: number; formId: number; formName: string; versionId: number; versionNo: number;
  fields: FormField[]; values: Record<string, unknown>; empId: number; title: string; status: FormRequestStatus;
  submittedAt: string; decidedAt: string | null; checks: Record<string, CheckMark>;
}

/** 결재선 단계(결재 모듈 템플릿 API). */
export type ApproverKind = 'DEPT_HEAD' | 'UPPER_DEPT_HEAD' | 'POSITION' | 'ROLE' | 'EMPLOYEE';
export const APPROVER_KIND_LABEL: Record<ApproverKind, string> = {
  DEPT_HEAD: '부서장', UPPER_DEPT_HEAD: '상위 부서장', POSITION: '직책(코드)', ROLE: '역할(ADMIN·HR·PAYROLL)', EMPLOYEE: '특정 사원(사원 ID)',
};
export const needsRef = (k: ApproverKind) => k === 'POSITION' || k === 'ROLE' || k === 'EMPLOYEE';
export interface TemplateStep { approverKind: ApproverKind; approverRef: string | null; skipIfSelf: boolean }
export interface TemplateView { templateId: number; requestType: string; validFrom: string; validTo: string | null; createdBy: string; steps: TemplateStep[] }

export interface FormApi {
  forms(): Promise<FormView[]>;
  create(input: { formKey: string; name: string; target: TargetRule | null; limit?: FormLimitRule | null }): Promise<FormView>;
  update(formId: number, input: { name: string; target: TargetRule | null; use: boolean; limit: FormLimitRule | null }): Promise<FormView>;
  versions(formId: number): Promise<VersionView[]>;
  createVersion(formId: number, input: { effectiveFrom: string; fields: FormField[]; linkType: LinkType; payrollLink?: PayrollLinkRule | null }): Promise<VersionView>;
  /** 급여 연계 항목(#298). */
  payItems(): Promise<PayItemOption[]>;
  /** 양식 하나의 신청서(최근 200건). */
  requests(formId: number): Promise<ManagedRequest[]>;
  /** 승인 후 취소: 반영 월 마감 전이면 원장 줄 취소, 마감 후면 다음 열린 급여 월에 반대 금액 정산 줄(서버). */
  cancelRequest(formId: number, requestId: number, reason: string): Promise<ManagedRequest>;
  templates(requestType: string): Promise<TemplateView[]>;
  createTemplate(input: { requestType: string; validFrom: string; steps: TemplateStep[] }): Promise<TemplateView>;
  /** 결재선을 붙일 수 있는 신청 유형(휴가·연장근로·근태 정정 등 + 사용자 양식 CUSTOM:키). 끈 모듈의 유형은 서버가 뺀다. */
  requestTypes?(): Promise<RequestTypeView[]>;
  available(): Promise<AvailableForm[]>;
  submit(formId: number, values: Record<string, unknown>): Promise<FormRequestDetail>;
  mine(): Promise<FormRequestSummary[]>;
  get(requestId: number): Promise<FormRequestDetail>;
  /** 결재자 확인 칸 체크(#294). 지금 결재 차례인 결재자만 된다(서버 검사). */
  check(requestId: number, checks: Record<string, boolean>): Promise<FormRequestDetail>;
}

export interface RequestTypeView { requestType: string; label: string }

export const httpFormApi: FormApi = {
  forms: () => call('GET', '/forms'),
  create: (input) => call('POST', '/forms', input),
  update: (formId, input) => call('PUT', `/forms/${formId}`, input),
  versions: (formId) => call('GET', `/forms/${formId}/versions`),
  createVersion: (formId, input) => call('POST', `/forms/${formId}/versions`, input),
  payItems: () => call('GET', '/forms/pay-items'),
  requests: (formId) => call('GET', `/forms/${formId}/requests`),
  cancelRequest: (formId, requestId, reason) => call('POST', `/forms/${formId}/requests/${requestId}/cancel`, { reason }),
  templates: (requestType) => call('GET', `/approvals/templates?requestType=${encodeURIComponent(requestType)}`),
  createTemplate: (input) => call('POST', '/approvals/templates', input),
  requestTypes: () => call('GET', '/approvals/request-types'),
  available: () => call('GET', '/form-requests/available'),
  submit: (formId, values) => call('POST', '/form-requests', { formId, values }),
  mine: () => call('GET', '/form-requests/mine'),
  get: (requestId) => call('GET', `/form-requests/${requestId}`),
  check: (requestId, checks) => call('PUT', `/form-requests/${requestId}/checks`, { checks }),
};

// ---- 한도(서버 FormLimit 과 같은 규칙. 화면 표시·데모용이고 서버가 다시 센다) ----

/** 남은 한도 안내 한 줄. 예: "연 2회·2,000,000원 중 남은 1회·500,000원". */
export function limitText(rule: FormLimitRule, u: FormLimitUsage): string {
  return `${limitMaxText(rule)} 중 남은 ${limitLeftText(u)}`;
}
const countAmount = (count: number | null, amount: number | null) =>
  [count !== null ? `${count}회` : null, amount !== null ? `${amount.toLocaleString('ko-KR')}원` : null].filter(Boolean).join('·');
/** 예: "연 2회·2,000,000원". */
export const limitMaxText = (rule: FormLimitRule) => `${LIMIT_PERIOD_LABEL[rule.period]} ${countAmount(rule.maxCount, rule.maxAmount)}`;
/** 예: "1회·500,000원". */
export const limitLeftText = (u: FormLimitUsage) => countAmount(u.remainingCount, u.remainingAmount);

/** 아직 쓰지 않은 기준 칸 값의 사용량(한도 그대로). */
export const unusedLimit = (rule: FormLimitRule, perValue: string | null): FormLimitUsage =>
  ({ perValue, count: 0, amount: 0, remainingCount: rule.maxCount, remainingAmount: rule.maxAmount });

const periodRange = (p: LimitPeriod, date: string): [string, string] | null => {
  const [y, m] = date.split('-').map(Number);
  const pad = (n: number) => String(n).padStart(2, '0');
  if (p === 'YEAR') return [`${y}-01-01`, `${y + 1}-01-01`];
  if (p === 'HALF') return m <= 6 ? [`${y}-01-01`, `${y}-07-01`] : [`${y}-07-01`, `${y + 1}-01-01`];
  if (p === 'MONTH') return [`${y}-${pad(m)}-01`, m === 12 ? `${y + 1}-01-01` : `${y}-${pad(m + 1)}-01`];
  return null;
};

/** 센 신청서 값들로 기준 칸 값별 사용량(서버 FormLimit.usages 와 같은 규칙). */
export function limitUsages(rule: FormLimitRule, counted: Record<string, unknown>[]): FormLimitUsage[] {
  const sum = new Map<string, { count: number; amount: number }>();
  for (const v of counted) {
    const key = rule.perField ? String(v[rule.perField] ?? '').trim() : '';
    const s = sum.get(key) ?? { count: 0, amount: 0 };
    const a = rule.amountField ? v[rule.amountField] : 0;
    sum.set(key, { count: s.count + 1, amount: s.amount + (typeof a === 'number' ? a : 0) });
  }
  if (!rule.perField && !sum.size) sum.set('', { count: 0, amount: 0 });
  return [...sum].map(([k, s]) => ({
    perValue: rule.perField ? k : null, count: s.count, amount: s.amount,
    remainingCount: rule.maxCount === null ? null : Math.max(0, rule.maxCount - s.count),
    remainingAmount: rule.maxAmount === null ? null : Math.max(0, rule.maxAmount - s.amount),
  }));
}

// ---- 칸 조건(서버 FormSchema.matchesAll 과 같은 규칙: 같은 양식 앞쪽 칸 값 비교, AND) ----

export function matchesAll(conds: FormCondition[] | null, values: Record<string, unknown>): boolean {
  return (conds ?? []).every((c) => {
    const v = values[c.field];
    const hit = v !== undefined && v !== null && v !== '' && c.values.includes(String(v));
    return c.op === 'IN' ? hit : !hit;
  });
}

/** 화면에서 체크 해제로 보이는 미입력 체크박스도 조건식과 제출에서는 false 로 취급한다. */
export function normalizeFormValues(fields: FormField[], values: Record<string, unknown>): Record<string, unknown> {
  const normalized = { ...values };
  for (const field of fields) {
    if (field.type === 'CHECKBOX' && normalized[field.key] === undefined) normalized[field.key] = false;
  }
  return normalized;
}

/** 지금 값으로 보이는 칸과 필수 여부. 숨은 칸은 서버가 값을 버리므로 화면도 보내지 않는다. */
export function visibleFields(fields: FormField[], values: Record<string, unknown>): { field: FormField; required: boolean }[] {
  const normalized = normalizeFormValues(fields, values);
  const shown: Record<string, unknown> = {};
  const out: { field: FormField; required: boolean }[] = [];
  for (const f of fields) {
    // 결재자 확인 칸은 신청자가 채우지 않는다(서버도 신청 값으로 받지 않는다).
    if (f.type === 'APPROVER_CHECK') continue;
    if (!matchesAll(f.showIf, shown)) continue;
    if (normalized[f.key] !== undefined) shown[f.key] = normalized[f.key];
    out.push({ field: f, required: f.required || (!!f.requiredIf?.length && matchesAll(f.requiredIf, shown)) });
  }
  return out;
}

const isEmpty = (v: unknown) => v === undefined || v === null || v === '' || v === false
  || (typeof v === 'object' && v !== null && Object.values(v).some((x) => x === '' || x === undefined));

const isPartialRange = (v: unknown) => {
  if (typeof v !== 'object' || v === null) return false;
  const range = v as { from?: unknown; to?: unknown };
  const hasFrom = range.from !== undefined && range.from !== '';
  const hasTo = range.to !== undefined && range.to !== '';
  return hasFrom !== hasTo;
};

/** 제출 값(보이는 칸만, 빈 값은 뺀다)과 화면 검증 오류(첫 오류 하나). */
export function collectValues(fields: FormField[], values: Record<string, unknown>): { values: Record<string, unknown>; error: string | null } {
  const normalized = normalizeFormValues(fields, values);
  const out: Record<string, unknown> = {};
  for (const { field, required } of visibleFields(fields, normalized)) {
    const v = normalized[field.key];
    if ((field.type === 'DATE_RANGE' || field.type === 'TIME_RANGE') && isPartialRange(v)) {
      return { values: out, error: `'${field.label}' 칸의 시작과 끝을 모두 입력해 주세요` };
    }
    if (isEmpty(v)) {
      if (required) return { values: out, error: `'${field.label}' 칸을 입력해 주세요` };
      if (field.type === 'CHECKBOX' && v === false) out[field.key] = false;
      continue;
    }
    out[field.key] = v;
  }
  return { values: out, error: null };
}

export const emptyField = (type: FieldType, taken: string[]): FormField => {
  let n = taken.length + 1;
  while (taken.includes(`field${n}`)) n++;
  return {
    key: `field${n}`, label: FIELD_TYPE_LABEL[type], type, required: false, min: null, max: null, maxLength: null,
    options: type === 'SELECT' ? [{ value: 'A', label: '선택지 1' }] : null, codeGroup: null, showIf: null, requiredIf: null,
  };
};

export const ACCOUNT_FIELDS: FormField[] = [
  { ...emptyField('SELECT', []), key: 'bankCode', label: '은행', required: true, options: null, codeGroup: 'PAY_BANK' },
  { ...emptyField('TEXT', []), key: 'accountNo', label: '계좌번호', required: true, maxLength: 60 },
  { ...emptyField('TEXT', []), key: 'holderName', label: '예금주', required: true, maxLength: 100 },
  { ...emptyField('DATE', []), key: 'effectiveFrom', label: '적용 시작일', required: true },
];

/**
 * 원천징수 비율 변경 양식(#512). 비율 선택지는 서버가 버전 적용 시작일의 법령 기준값(legal_rate)으로 붙이므로
 * 화면은 적용 시작일 칸만 보낸다(비율 값을 화면에 적지 않음).
 */
export const WITHHOLDING_FIELDS: FormField[] = [
  { ...emptyField('DATE', []), key: 'effectiveFrom', label: '적용 시작일', required: true },
];

/**
 * 첫 양식 시드 "경조사 신청"(#218). DB 데모 시드(`seed/employee_demo_seed.sql`)와 같은 칸이다.
 * 휴가는 근태 코드 연계, 경조금은 복리후생 연계로 나중에 붙인다(결정 필요 9 — 1차 연계는 '없음'). 일수·금액 같은 기준값은 넣지 않는다.
 */
export const CONDOLENCE_FIELDS: FormField[] = [
  { key: 'kind', label: '경조 구분', type: 'SELECT', required: true, min: null, max: null, maxLength: null, codeGroup: null, showIf: null, requiredIf: null,
    options: [
      { value: 'MARRIAGE_SELF', label: '본인 결혼' }, { value: 'MARRIAGE_CHILD', label: '자녀 결혼' },
      { value: 'DEATH_SPOUSE', label: '배우자 사망' }, { value: 'DEATH_PARENT', label: '부모·배우자 부모 사망' },
      { value: 'DEATH_CHILD', label: '자녀 사망' }, { value: 'DEATH_SIBLING', label: '형제자매 사망' },
    ] },
  { key: 'eventDate', label: '경조일', type: 'DATE', required: true, min: null, max: null, maxLength: null, options: null, codeGroup: null, showIf: null, requiredIf: null },
  { key: 'deceasedName', label: '고인 성명', type: 'TEXT', required: false, min: null, max: null, maxLength: 50, options: null, codeGroup: null,
    showIf: [{ field: 'kind', op: 'IN', values: ['DEATH_SPOUSE', 'DEATH_PARENT', 'DEATH_CHILD', 'DEATH_SIBLING'] }],
    requiredIf: [{ field: 'kind', op: 'IN', values: ['DEATH_SPOUSE', 'DEATH_PARENT', 'DEATH_CHILD', 'DEATH_SIBLING'] }] },
  { key: 'leavePeriod', label: '휴가 희망 기간', type: 'DATE_RANGE', required: false, min: null, max: null, maxLength: null, options: null, codeGroup: null, showIf: null, requiredIf: null },
  { key: 'memo', label: '비고', type: 'TEXTAREA', required: false, min: null, max: null, maxLength: 500, options: null, codeGroup: null, showIf: null, requiredIf: null },
];

// ---- 메모리 구현(VITE_API=mock 데모·테스트). 서버처럼 버전은 고치지 않고 새로 만든다. ----

/** 데모 급여항목. 과세 구분은 가상 회사 설정 예시이며 법령 판단이 아니다(실제는 급여항목 관리에서 정한다). */
export const MOCK_PAY_ITEMS: PayItemOption[] = [
  { itemCode: 'SCHOOL_AID', itemName: '자녀 학자금', itemKind: 'PAY', taxType: 'TAXABLE' },
  { itemCode: 'SELF_EDU', itemName: '본인 학자금', itemKind: 'PAY', taxType: 'TAXABLE' },
  { itemCode: 'NONTAX_SAMPLE', itemName: '비과세 예시 항목', itemKind: 'PAY', taxType: 'NONTAX' },
];

export function createMockFormApi(opts: {
  today?: string;
  empId?: number;
  registerApproval?: (requestType: string, request: FormRequestDetail, onStatus: (status: FormRequestStatus, decidedAt: string) => void) => void;
} = {}): FormApi {
  const today = opts.today ?? seoulToday();
  const empId = opts.empId ?? 1;
  let seq = 100;
  const stamp = () => `${today}T09:00:00`;
  const forms: (Omit<FormView, 'currentVersion'>)[] = [];
  const versions: (VersionView & { formId: number })[] = [];
  const templates: TemplateView[] = [];
  const requests: FormRequestDetail[] = [];
  const cancels = new Map<number, { by: string; at: string; reason: string }>();
  const current =(formId: number) => versions.filter((v) => v.formId === formId && v.effectiveFrom <= today)
    .sort((a, b) => b.effectiveFrom.localeCompare(a.effectiveFrom))[0] ?? null;
  const view = (f: Omit<FormView, 'currentVersion'>): FormView => structuredClone({ ...f, currentVersion: current(f.formId) });
  /** 한도에 세는 신청서 값: 같은 양식·이 사원·진행 중·승인, 기간 안(신청일 기준). 반려·회수는 세지 않는다. */
  const counted = (formId: number, rule: FormLimitRule) => {
    const range = periodRange(rule.period, today);
    return requests.filter((r) => r.formId === formId && r.empId === empId && (r.status === 'IN_PROGRESS' || r.status === 'APPROVED')
      && (!range || (r.submittedAt.slice(0, 10) >= range[0] && r.submittedAt.slice(0, 10) < range[1]))).map((r) => r.values);
  };
  const find = (formId: number) => {
    const f = forms.find((x) => x.formId === formId);
    if (!f) throw new Error('양식을 찾을 수 없어요');
    return f;
  };
  // 시드: 경조사 신청
  forms.push({ formId: 1, formKey: 'CONDOLENCE', requestType: 'CUSTOM:CONDOLENCE', name: '경조사 신청', target: null, use: true, limit: null });
  versions.push({ formId: 1, versionId: 1, versionNo: 1, effectiveFrom: '2026-01-01', fields: CONDOLENCE_FIELDS, linkType: 'NONE', createdBy: 'seed', createdAt: '2026-01-01T00:00:00' });
  templates.push({ templateId: 1, requestType: 'CUSTOM:CONDOLENCE', validFrom: '2026-01-01', validTo: null, createdBy: 'seed', steps: [{ approverKind: 'DEPT_HEAD', approverRef: null, skipIfSelf: true }] });

  return {
    forms: async () => forms.map(view),
    create: async ({ formKey, name, target, limit = null }) => {
      if (!/^[A-Z][A-Z0-9_]{0,19}$/.test(formKey)) throw new Error('양식 키는 영문 대문자로 시작하는 20자 이내 대문자·숫자·_ 예요');
      if (forms.some((f) => f.formKey === formKey)) throw new Error('이미 있는 양식 키예요');
      const f = { formId: ++seq, formKey, requestType: `CUSTOM:${formKey}`, name: name.trim(), target, use: true, limit };
      forms.push(f);
      return view(f);
    },
    update: async (formId, { name, target, use, limit }) => {
      const f = find(formId);
      if (limit && limit.maxCount === null && limit.maxAmount === null) throw new Error('한도는 횟수나 금액 중 하나 이상 정해 주세요');
      if (limit && (limit.maxAmount !== null) !== !!limit.amountField) throw new Error('금액 한도와 금액 칸은 함께 정해 주세요');
      Object.assign(f, { name: name.trim(), target, use, limit });
      return view(f);
    },
    versions: async (formId) => structuredClone(versions.filter((v) => v.formId === formId)).reverse(),
    createVersion: async (formId, { effectiveFrom, fields, linkType, payrollLink = null }) => {
      find(formId);
      if (effectiveFrom < today) throw new Error('적용 시작일은 오늘 이후여야 해요');
      if (!fields.length) throw new Error('칸을 하나 이상 넣어 주세요');
      const mine = versions.filter((v) => v.formId === formId);
      if (mine.some((v) => v.effectiveFrom === effectiveFrom)) throw new Error('같은 적용 시작일 버전이 이미 있어요');
      if (linkType === 'PAYROLL') {
        if (!payrollLink) throw new Error('급여 연계 설정을 보내 주세요');
        const warn = payrollLinkWarning(payrollLink, fields, MOCK_PAY_ITEMS);
        if (warn) throw new Error(warn);
      }
      const v = { formId, versionId: ++seq, versionNo: mine.length + 1, effectiveFrom, fields: structuredClone(fields), linkType,
        payrollLink: linkType === 'PAYROLL' ? structuredClone(payrollLink) : null, createdBy: 'demo', createdAt: stamp() };
      versions.push(v);
      return structuredClone(v);
    },
    payItems: async () => structuredClone(MOCK_PAY_ITEMS),
    requests: async (formId) => requests.filter((r) => r.formId === formId).map((r) => ({
      requestId: r.requestId, empId: r.empId, title: r.title, status: r.status, submittedAt: r.submittedAt, decidedAt: r.decidedAt,
      cancelledBy: cancels.get(r.requestId)?.by ?? null, cancelledAt: cancels.get(r.requestId)?.at ?? null, cancelReason: cancels.get(r.requestId)?.reason ?? null,
    })).reverse(),
    cancelRequest: async (formId, requestId, reason) => {
      const r = requests.find((x) => x.requestId === requestId && x.formId === formId);
      if (!r) throw new Error('신청서를 찾을 수 없어요');
      if (!reason.trim() || reason.trim().length > 300) throw new Error('취소 사유를 300자 이내로 적어 주세요');
      if (r.status !== 'APPROVED') throw new Error('승인된 신청서만 취소할 수 있어요');
      r.status = 'CANCELLED';
      cancels.set(requestId, { by: 'demo', at: stamp(), reason: reason.trim() });
      return { requestId, empId: r.empId, title: r.title, status: r.status, submittedAt: r.submittedAt, decidedAt: r.decidedAt, cancelledBy: 'demo', cancelledAt: stamp(), cancelReason: reason.trim() };
    },
    templates: async (requestType) => structuredClone(templates.filter((t) => t.requestType === requestType)),
    requestTypes: async () => [
      { requestType: 'LEAVE', label: '휴가' }, { requestType: 'OVERTIME', label: '연장·휴일근로' },
      { requestType: 'ATTENDANCE_EXCEPTION', label: '근태 정정' },
      ...forms.map((f) => ({ requestType: `CUSTOM:${f.formKey}`, label: f.name })),
    ],
    createTemplate: async ({ requestType, validFrom, steps }) => {
      for (const t of templates) if (t.requestType === requestType && t.validTo === null && t.validFrom < validFrom) t.validTo = validFrom;
      const t = { templateId: ++seq, requestType, validFrom, validTo: null, createdBy: 'demo', steps: structuredClone(steps) };
      templates.push(t);
      return structuredClone(t);
    },
    available: async () => forms.filter((f) => f.use && current(f.formId)).map((f) => {
      const v = current(f.formId)!;
      return structuredClone({ formId: f.formId, name: f.name, requestType: f.requestType, versionId: v.versionId, versionNo: v.versionNo, fields: v.fields,
        limit: f.limit, usages: f.limit ? limitUsages(f.limit, counted(f.formId, f.limit)) : [] });
    }),
    submit: async (formId, values) => {
      const f = find(formId);
      const v = current(formId);
      if (!v || !f.use) throw new Error('지금 쓸 수 없는 양식이에요');
      const checked = collectValues(v.fields, values);
      if (v.linkType === 'PAY_ACCOUNT') {
        const digits = String(checked.values.accountNo ?? '').replace(/[- ]/g, '');
        if (!/^\d{1,30}$/.test(digits)) throw new Error('계좌번호를 확인해 주세요');
        checked.values.accountNo = digits.length > 4 ? '*'.repeat(digits.length - 4) + digits.slice(-4) : '*'.repeat(digits.length);
      }
      if (checked.error) throw new Error(checked.error);
      if (f.limit) {
        const rule = f.limit;
        const per = rule.perField ? String(checked.values[rule.perField] ?? '').trim() : null;
        const used = limitUsages(rule, counted(formId, rule)).find((u) => u.perValue === per) ?? unusedLimit(rule, per);
        const a = rule.amountField ? checked.values[rule.amountField] : 0;
        const amount = typeof a === 'number' ? a : 0;
        if (rule.maxCount !== null && used.count + 1 > rule.maxCount) throw new Error(`${LIMIT_PERIOD_LABEL[rule.period]} ${rule.maxCount}회까지 신청할 수 있어요`);
        if (rule.maxAmount !== null && used.amount + amount > rule.maxAmount) throw new Error(`${LIMIT_PERIOD_LABEL[rule.period]} ${rule.maxAmount}원까지 신청할 수 있어요`);
      }
      const r: FormRequestDetail = {
        requestId: ++seq, formId, formName: f.name, versionId: v.versionId, versionNo: v.versionNo, fields: structuredClone(v.fields),
        values: checked.values, empId, title: f.name, status: 'IN_PROGRESS', submittedAt: stamp(), decidedAt: null, checks: {},
      };
      requests.push(r);
      opts.registerApproval?.(f.requestType, structuredClone(r), (status, decidedAt) => {
        r.status = status;
        r.decidedAt = decidedAt;
      });
      return structuredClone(r);
    },
    mine: async () => requests.map((r) => ({ requestId: r.requestId, formId: r.formId, title: r.title, status: r.status, submittedAt: r.submittedAt, decidedAt: r.decidedAt })).reverse(),
    get: async (requestId) => {
      const r = requests.find((x) => x.requestId === requestId);
      if (!r) throw new Error('신청서를 찾을 수 없어요');
      return structuredClone(r);
    },
    check: async (requestId, checks) => {
      const r = requests.find((x) => x.requestId === requestId);
      if (!r) throw new Error('신청서를 찾을 수 없어요');
      if (r.status !== 'IN_PROGRESS') throw new Error('결재 중인 신청서만 확인할 수 있어요');
      for (const [key, on] of Object.entries(checks)) {
        if (!r.fields.some((f) => f.key === key && f.type === 'APPROVER_CHECK')) throw new Error('결재자 확인 칸이 아니에요');
        r.checks[key] = { checked: on, empId, at: stamp() };
      }
      return structuredClone(r);
    },
  };
}

export const formApi: FormApi = import.meta.env.VITE_API === 'mock'
  ? createMockFormApi({ registerApproval: registerMockFormRequest })
  : httpFormApi;

export { EMPTY_TARGET_RULE };
