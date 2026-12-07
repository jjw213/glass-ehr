import { call } from './http';
import { EMPTY_TARGET_RULE, type TargetRule } from './targetRules';
import { seoulToday } from '../lib/orgTree';
import { registerMockFormRequest } from './overtime';

/**
 * 신청서 양식 빌더 API(#217 서버, #218 화면, docs/common-parts-design.md 4장).
 * 칸 정의·검증 규칙은 서버 `FormSchema` 와 같다. 화면 검증은 안내용이고 서버가 저장된 버전으로 다시 검증한다(4.2).
 */

/** 칸 종류(4.1). FILE 은 파일 저장소가 연결되기 전이라 서버가 거부해 화면에서 고를 수 없게 한다. */
export type FieldType = 'TEXT' | 'TEXTAREA' | 'NUMBER' | 'MONEY' | 'DATE' | 'DATE_RANGE' | 'TIME_RANGE' | 'SELECT' | 'CHECKBOX' | 'EMPLOYEE';

export const FIELD_TYPE_LABEL: Record<FieldType, string> = {
  TEXT: '한 줄 글', TEXTAREA: '여러 줄 글', NUMBER: '숫자', MONEY: '금액(원)', DATE: '날짜', DATE_RANGE: '기간',
  TIME_RANGE: '시간대', SELECT: '선택', CHECKBOX: '체크', EMPLOYEE: '사원',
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

export type LinkType = 'NONE';

export interface VersionView {
  versionId: number; versionNo: number; effectiveFrom: string; fields: FormField[]; linkType: LinkType;
  createdBy: string; createdAt: string;
}

export interface FormView {
  formId: number; formKey: string; requestType: string; name: string; target: TargetRule | null; use: boolean;
  currentVersion: VersionView | null;
}

export interface AvailableForm { formId: number; name: string; requestType: string; versionId: number; versionNo: number; fields: FormField[] }

export type FormRequestStatus = 'IN_PROGRESS' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN';

export interface FormRequestSummary { requestId: number; formId: number; title: string; status: FormRequestStatus; submittedAt: string; decidedAt: string | null }

/** 신청서 상세. fields 는 제출 당시 버전의 칸이다(4.5). 결재함 상세의 requestDetail 도 이 모양이다. */
export interface FormRequestDetail {
  requestId: number; formId: number; formName: string; versionId: number; versionNo: number;
  fields: FormField[]; values: Record<string, unknown>; empId: number; title: string; status: FormRequestStatus;
  submittedAt: string; decidedAt: string | null;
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
  create(input: { formKey: string; name: string; target: TargetRule | null }): Promise<FormView>;
  update(formId: number, input: { name: string; target: TargetRule | null; use: boolean }): Promise<FormView>;
  versions(formId: number): Promise<VersionView[]>;
  createVersion(formId: number, input: { effectiveFrom: string; fields: FormField[]; linkType: LinkType }): Promise<VersionView>;
  templates(requestType: string): Promise<TemplateView[]>;
  createTemplate(input: { requestType: string; validFrom: string; steps: TemplateStep[] }): Promise<TemplateView>;
  available(): Promise<AvailableForm[]>;
  submit(formId: number, values: Record<string, unknown>): Promise<FormRequestDetail>;
  mine(): Promise<FormRequestSummary[]>;
  get(requestId: number): Promise<FormRequestDetail>;
}

export const httpFormApi: FormApi = {
  forms: () => call('GET', '/forms'),
  create: (input) => call('POST', '/forms', input),
  update: (formId, input) => call('PUT', `/forms/${formId}`, input),
  versions: (formId) => call('GET', `/forms/${formId}/versions`),
  createVersion: (formId, input) => call('POST', `/forms/${formId}/versions`, input),
  templates: (requestType) => call('GET', `/approvals/templates?requestType=${encodeURIComponent(requestType)}`),
  createTemplate: (input) => call('POST', '/approvals/templates', input),
  available: () => call('GET', '/form-requests/available'),
  submit: (formId, values) => call('POST', '/form-requests', { formId, values }),
  mine: () => call('GET', '/form-requests/mine'),
  get: (requestId) => call('GET', `/form-requests/${requestId}`),
};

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
  const current = (formId: number) => versions.filter((v) => v.formId === formId && v.effectiveFrom <= today)
    .sort((a, b) => b.effectiveFrom.localeCompare(a.effectiveFrom))[0] ?? null;
  const view = (f: Omit<FormView, 'currentVersion'>): FormView => structuredClone({ ...f, currentVersion: current(f.formId) });
  const find = (formId: number) => {
    const f = forms.find((x) => x.formId === formId);
    if (!f) throw new Error('양식을 찾을 수 없어요');
    return f;
  };
  // 시드: 경조사 신청
  forms.push({ formId: 1, formKey: 'CONDOLENCE', requestType: 'CUSTOM:CONDOLENCE', name: '경조사 신청', target: null, use: true });
  versions.push({ formId: 1, versionId: 1, versionNo: 1, effectiveFrom: '2026-01-01', fields: CONDOLENCE_FIELDS, linkType: 'NONE', createdBy: 'seed', createdAt: '2026-01-01T00:00:00' });
  templates.push({ templateId: 1, requestType: 'CUSTOM:CONDOLENCE', validFrom: '2026-01-01', validTo: null, createdBy: 'seed', steps: [{ approverKind: 'DEPT_HEAD', approverRef: null, skipIfSelf: true }] });

  return {
    forms: async () => forms.map(view),
    create: async ({ formKey, name, target }) => {
      if (!/^[A-Z][A-Z0-9_]{0,19}$/.test(formKey)) throw new Error('양식 키는 영문 대문자로 시작하는 20자 이내 대문자·숫자·_ 예요');
      if (forms.some((f) => f.formKey === formKey)) throw new Error('이미 있는 양식 키예요');
      const f = { formId: ++seq, formKey, requestType: `CUSTOM:${formKey}`, name: name.trim(), target, use: true };
      forms.push(f);
      return view(f);
    },
    update: async (formId, { name, target, use }) => {
      const f = find(formId);
      Object.assign(f, { name: name.trim(), target, use });
      return view(f);
    },
    versions: async (formId) => structuredClone(versions.filter((v) => v.formId === formId)).reverse(),
    createVersion: async (formId, { effectiveFrom, fields, linkType }) => {
      find(formId);
      if (effectiveFrom < today) throw new Error('적용 시작일은 오늘 이후여야 해요');
      if (!fields.length) throw new Error('칸을 하나 이상 넣어 주세요');
      const mine = versions.filter((v) => v.formId === formId);
      if (mine.some((v) => v.effectiveFrom === effectiveFrom)) throw new Error('같은 적용 시작일 버전이 이미 있어요');
      const v = { formId, versionId: ++seq, versionNo: mine.length + 1, effectiveFrom, fields: structuredClone(fields), linkType, createdBy: 'demo', createdAt: stamp() };
      versions.push(v);
      return structuredClone(v);
    },
    templates: async (requestType) => structuredClone(templates.filter((t) => t.requestType === requestType)),
    createTemplate: async ({ requestType, validFrom, steps }) => {
      for (const t of templates) if (t.requestType === requestType && t.validTo === null && t.validFrom < validFrom) t.validTo = validFrom;
      const t = { templateId: ++seq, requestType, validFrom, validTo: null, createdBy: 'demo', steps: structuredClone(steps) };
      templates.push(t);
      return structuredClone(t);
    },
    available: async () => forms.filter((f) => f.use && current(f.formId)).map((f) => {
      const v = current(f.formId)!;
      return structuredClone({ formId: f.formId, name: f.name, requestType: f.requestType, versionId: v.versionId, versionNo: v.versionNo, fields: v.fields });
    }),
    submit: async (formId, values) => {
      const f = find(formId);
      const v = current(formId);
      if (!v || !f.use) throw new Error('지금 쓸 수 없는 양식이에요');
      const checked = collectValues(v.fields, values);
      if (checked.error) throw new Error(checked.error);
      const r: FormRequestDetail = {
        requestId: ++seq, formId, formName: f.name, versionId: v.versionId, versionNo: v.versionNo, fields: structuredClone(v.fields),
        values: checked.values, empId, title: f.name, status: 'IN_PROGRESS', submittedAt: stamp(), decidedAt: null,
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
  };
}

export const formApi: FormApi = import.meta.env.VITE_API === 'mock'
  ? createMockFormApi({ registerApproval: registerMockFormRequest })
  : httpFormApi;

export { EMPTY_TARGET_RULE };
