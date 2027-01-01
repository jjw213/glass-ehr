import { useEffect, useId, useState } from 'react';
import { codeApi as defaultCodeApi, type Code, type CodeApi } from '../api/codes';
import { normalizeFormValues, visibleFields, type CheckMark, type FormField } from '../api/forms';
import type { EmployeeSearchApi } from '../api/employeeSearch';
import { EmployeePicker } from './EmployeePicker';
import { DateField, MoneyInput, TimeField, won } from './ui';

/**
 * 신청서 칸 그리기(#218). 양식 칸 정의(docs/common-parts-design.md 4.1)에서 입력 화면을 자동으로 만든다.
 * 관리자 미리보기와 사원 신청 화면이 같은 부품을 쓴다. 숨은 칸(showIf)은 그리지 않고, requiredIf 는 필수 표시만 바꾼다.
 */
export function FormFieldsInput({ fields, values, onChange, codeApi = defaultCodeApi, employeeSearchApi, disabled }: {
  fields: FormField[]; values: Record<string, unknown>; onChange: (next: Record<string, unknown>) => void;
  codeApi?: CodeApi; employeeSearchApi?: EmployeeSearchApi; disabled?: boolean;
}) {
  const [codes, setCodes] = useState<Record<string, Code[]>>({});
  const groups = [...new Set(fields.filter((f) => f.type === 'SELECT' && !f.options?.length && f.codeGroup).map((f) => f.codeGroup!))].sort().join(',');
  useEffect(() => {
    if (!groups) return;
    let alive = true;
    codeApi.activeCodes(groups.split(',')).then((c) => { if (alive) setCodes(c); }, () => { if (alive) setCodes({}); });
    return () => { alive = false; };
  }, [codeApi, groups]);

  const normalized = normalizeFormValues(fields, values);
  const set = (key: string, v: unknown) => onChange({ ...normalized, [key]: v });
  return (
    <div className="form-fields">
      {visibleFields(fields, normalized).map(({ field, required }) => (
        <FieldInput key={field.key} field={field} required={required} value={normalized[field.key]} disabled={disabled}
          employeeSearchApi={employeeSearchApi}
          choices={field.options?.length ? field.options : (codes[field.codeGroup ?? ''] ?? []).map((c) => ({ value: c.code, label: c.name }))}
          onChange={(v) => set(field.key, v)} />
      ))}
    </div>
  );
}

type Range = { from: string; to: string };
const rangeOf = (v: unknown): Range => (v && typeof v === 'object' ? { from: '', to: '', ...(v as Partial<Range>) } : { from: '', to: '' });
const intOrEmpty = (s: string) => (s === '' ? '' : Number.isSafeInteger(Number(s)) ? Number(s) : s);

function FieldInput({ field, required, value, onChange, choices, disabled, employeeSearchApi }: {
  field: FormField; required: boolean; value: unknown; onChange: (v: unknown) => void;
  choices: { value: string; label: string }[]; disabled?: boolean; employeeSearchApi?: EmployeeSearchApi;
}) {
  const id = useId();
  const label = <span className="field__label">{field.label}{required && <span aria-hidden="true"> *</span>}</span>;
  const str = typeof value === 'string' || typeof value === 'number' ? String(value) : '';
  const common = { id, className: 'input', disabled, required, 'aria-required': required };
  if (field.type === 'CHECKBOX') {
    return (
      <label className="check" htmlFor={id}>
        <input id={id} type="checkbox" disabled={disabled} checked={value === true} onChange={(e) => onChange(e.target.checked)} />
        <span>{field.label}{required && ' *'}</span>
      </label>
    );
  }
  if (field.type === 'EMPLOYEE') {
    // 사원 칸(#393): 이름·사번·부서로 찾아 한 명을 고른다. 저장 값은 예전처럼 사원 ID 숫자 하나다.
    return (
      <fieldset className="field">
        <legend className="field__label">{field.label}{required && ' *'}</legend>
        <EmployeePicker label={field.label} multiple={false} required={required} disabled={disabled} api={employeeSearchApi}
          value={typeof value === 'number' ? [value] : []} onChange={(ids) => onChange(ids[0] ?? '')} />
      </fieldset>
    );
  }
  if (field.type === 'DATE_RANGE' || field.type === 'TIME_RANGE') {
    const r = rangeOf(value);
    const Picker = field.type === 'DATE_RANGE' ? DateField : TimeField;
    return (
      <fieldset className="field">
        <legend className="field__label">{field.label}{required && ' *'}</legend>
        {/* 날짜·시간 선택 부품(#263): 두 칸이 한 줄을 나눠 쓰고 360px 에서도 넘치지 않는다 */}
        <div className="range-field">
          <Picker aria-label={`${field.label} 시작`} disabled={disabled} value={r.from} onChange={(v) => onChange({ ...r, from: v })} />
          <span aria-hidden="true">~</span>
          <Picker aria-label={`${field.label} 끝`} disabled={disabled} value={r.to} onChange={(v) => onChange({ ...r, to: v })} />
        </div>
      </fieldset>
    );
  }
  let control;
  switch (field.type) {
    case 'TEXTAREA':
      control = <textarea {...common} rows={3} maxLength={field.maxLength ?? 2000} value={str} onChange={(e) => onChange(e.target.value)} />;
      break;
    case 'MONEY':
      // 금액은 쉼표로 보여 주고 정수만 보낸다(2026-12-30). 음수는 최소값이 음수일 때만.
      control = <MoneyInput {...common} allowNegative={field.min != null && field.min < 0}
        value={str} onChange={(v) => onChange(intOrEmpty(v))} />;
      break;
    case 'NUMBER':
      // 숫자는 정수만 보낸다(서버도 정수만 받는다, 부동소수점 금액 금지).
      control = <input {...common} type="number" step={1} min={field.min ?? undefined} max={field.max ?? undefined}
        value={str} onChange={(e) => onChange(intOrEmpty(e.target.value))} />;
      break;
    case 'DATE':
      control = <DateField id={id} disabled={disabled} required={required} value={str} onChange={onChange} />;
      break;
    case 'SELECT':
      control = (
        <select {...common} value={str} onChange={(e) => onChange(e.target.value)}>
          <option value="">선택해 주세요</option>
          {choices.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
        </select>
      );
      break;
    default:
      control = <input {...common} type="text" autoComplete={field.key === 'accountNo' ? 'off' : undefined}
        inputMode={field.key === 'accountNo' ? 'numeric' : undefined} maxLength={field.maxLength ?? 200} value={str} onChange={(e) => onChange(e.target.value)} />;
  }
  return <label className="field" htmlFor={id}>{label}{control}</label>;
}

/** 값 하나를 읽기 좋게. 선택값은 고정 선택지 이름으로 바꾼다(공통코드는 코드 그대로). */
export function formatFormValue(field: FormField, v: unknown): string {
  if (v === undefined || v === null) return '';
  if (field.type === 'CHECKBOX') return v === true ? '예' : '아니요';
  if (field.type === 'MONEY' && typeof v === 'number') return won(v);
  if (field.type === 'SELECT') return field.options?.find((o) => o.value === v)?.label ?? String(v);
  if (typeof v === 'object') { const r = rangeOf(v); return `${r.from} ~ ${r.to}`; }
  return String(v);
}

/** 제출된 신청서 보기(결재함·내 신청서). 칸은 신청서가 가리키는 버전의 것이다. */
export function FormValuesView({ fields, values }: { fields: FormField[]; values: Record<string, unknown> }) {
  const shown = fields.filter((f) => f.type !== 'APPROVER_CHECK' && values[f.key] !== undefined);
  if (!shown.length) return <p className="muted">입력한 값이 없어요</p>;
  return (
    <dl>
      {shown.map((f) => (
        <div key={f.key} style={{ display: 'contents' }}>
          <dt>{f.label}</dt><dd style={{ whiteSpace: 'pre-wrap' }}>{formatFormValue(f, values[f.key])}</dd>
        </div>
      ))}
    </dl>
  );
}

/**
 * 결재자 확인 칸(#294). onToggle 이 있으면(지금 결재 차례) 체크할 수 있고, 없으면 기록만 보인다.
 * 체크 기록(누가·언제)은 서버 신청서에 남는다. 필수 확인 칸을 체크하지 않으면 서버가 최종 승인을 막는다.
 */
export function ApproverChecks({ fields, checks, onToggle, disabled }: {
  fields: FormField[]; checks: Record<string, CheckMark>; onToggle?: (key: string, checked: boolean) => void; disabled?: boolean;
}) {
  const list = fields.filter((f) => f.type === 'APPROVER_CHECK');
  if (!list.length) return null;
  return (
    <section aria-label="결재자 확인">
      <h4>결재자 확인</h4>
      {list.map((f) => {
        const mark = checks[f.key];
        const note = mark ? ` (${mark.checked ? '확인' : '해제'} · 사원 ${mark.empId} · ${mark.at.slice(0, 16).replace('T', ' ')})` : '';
        return onToggle ? (
          <label key={f.key} className="check">
            <input type="checkbox" checked={mark?.checked === true} disabled={disabled} onChange={(e) => onToggle(f.key, e.target.checked)} />
            {' '}{f.label}{f.required && ' *'}<span className="muted sm">{note}</span>
          </label>
        ) : (
          <p key={f.key} className="sm">{mark?.checked ? '✔' : '—'} {f.label}<span className="muted">{note || ' (확인 전)'}</span></p>
        );
      })}
    </section>
  );
}
