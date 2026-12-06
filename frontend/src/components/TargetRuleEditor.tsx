/**
 * 대상자 조건 편집 공통 컴포넌트(#213, docs/common-parts-design.md 1장).
 * 조건 = 묶음(OR) 안 조건(AND) 두 단계, 개별 포함·제외, 기준일 미리보기(인원 수·명단).
 * 모든 설정 화면이 이 컴포넌트 하나를 쓴다(설계 1.5). 저장은 쓰는 화면이 value 를 받아 한다.
 *
 * 키보드: 모든 조작은 기본 button·select·input·checkbox 로만 한다(Tab·Space·Enter).
 * 조건·묶음을 추가하면 새 조건의 항목 선택으로, 지우면 바로 앞 조건(없으면 "묶음 추가")으로 초점을 옮긴다.
 */
import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { codeApi as defaultCodeApi, type CodeApi } from '../api/codes';
import { flattenDepts, type FlatDept } from '../api/employees';
import { orgApi as defaultOrgApi, type EmployeeSummary, type OrgApi } from '../api/org';
import {
  EMP_STATUS_LABEL, TARGET_CODE_GROUP, TARGET_FIELD_LABEL, TARGET_FIELDS, TENURE_UNIT_LABEL, targetRuleApi as defaultTargetApi,
  validateTargetRule, type TargetField, type TargetPreview, type TargetRule, type TargetRuleApi, type TargetRuleItem, type TenureUnit,
} from '../api/targetRules';
import { useCodes } from '../hooks/useCodes';

export interface TargetRuleEditorProps {
  value: TargetRule;
  onChange: (next: TargetRule) => void;
  /** 미리보기 기준일(YYYY-MM-DD). 쓰는 쪽이 정한다(설계 1.3). */
  date: string;
  api?: TargetRuleApi;
  orgApi?: OrgApi;
  codeApi?: CodeApi;
  disabled?: boolean;
}

const TENURE_OP_LABEL = { GTE: '이상', LT: '미만' } as const;

function newRule(field: TargetField): TargetRuleItem {
  if (field === 'TENURE') return { field, op: 'GTE', value: 1, unit: 'YEAR' };
  if (field === 'DEPT') return { field, op: 'IN', values: [], includeChildren: true };
  return { field, op: 'IN', values: [] };
}

type Option = { value: string; label: string; depth?: number };
interface ChecklistProps {
  name: string; values: string[]; disabled?: boolean; onToggle: (v: string, on: boolean) => void; children?: ReactNode;
}

function Checklist({ name, options, values, disabled, onToggle, children }: ChecklistProps & { options: Option[] }) {
  return (
    <fieldset className="target-rule__values">
      <legend className="sr-only">{name} 값</legend>
      {options.length === 0 && <p className="muted">고를 수 있는 값이 없어요</p>}
      {options.map((o) => (
        <label key={o.value} className="check" style={o.depth ? { paddingLeft: o.depth * 16 } : undefined}>
          <input type="checkbox" disabled={disabled} checked={values.includes(o.value)} onChange={(e) => onToggle(o.value, e.target.checked)} />
          {o.label}
        </label>
      ))}
      {children}
    </fieldset>
  );
}

/** 공통코드 항목의 값 목록(사용 중인 코드만). */
function CodeChecklist({ group, codes, ...rest }: ChecklistProps & { group: string; codes: CodeApi }) {
  const { codes: list } = useCodes(group, codes);
  return <Checklist {...rest} options={list.map((c) => ({ value: c.code, label: c.name }))} />;
}

function SiteCodeInput({ id, values, disabled, onChange }: {
  id: string; values: string[]; disabled?: boolean; onChange: (values: string[]) => void;
}) {
  const [text, setText] = useState(values.join(','));

  useEffect(() => {
    const parsedText = text.split(',').map((x) => x.trim()).filter(Boolean).join(',');
    if (parsedText !== values.join(',')) setText(values.join(','));
  }, [values, text]);

  return (
    <div className="field">
      <label className="field__label" htmlFor={id}>사업장 코드(쉼표로 구분)</label>
      <input id={id} className="input" disabled={disabled} value={text} placeholder="S01,S02"
        onChange={(e) => {
          const next = e.target.value;
          setText(next);
          onChange(next.split(',').map((x) => x.trim()).filter(Boolean));
        }} />
    </div>
  );
}

function RuleRow({ rule, index, groupIndex, depts, codes, disabled, onChange, onRemove, fieldRef }: {
  rule: TargetRuleItem; index: number; groupIndex: number; depts: FlatDept[]; codes: CodeApi; disabled?: boolean;
  onChange: (r: TargetRuleItem) => void; onRemove: () => void; fieldRef: (el: HTMLSelectElement | null) => void;
}) {
  const id = useId();
  const name = `묶음 ${groupIndex + 1} 조건 ${index + 1}`;
  const values = rule.values ?? [];
  const codeGroup = TARGET_CODE_GROUP[rule.field];
  const list: ChecklistProps = {
    name, values, disabled,
    onToggle: (v, on) => onChange({ ...rule, values: on ? [...values, v] : values.filter((x) => x !== v) }),
  };

  return (
    <li className="target-rule">
      <div className="target-rule__head">
        <label className="sr-only" htmlFor={`${id}-field`}>{name} 항목</label>
        <select id={`${id}-field`} ref={fieldRef} className="input" value={rule.field} disabled={disabled}
          onChange={(e) => onChange(newRule(e.target.value as TargetField))}>
          {TARGET_FIELDS.map((f) => <option key={f} value={f}>{TARGET_FIELD_LABEL[f]}</option>)}
        </select>
        {rule.field === 'TENURE' ? (
          <>
            <label className="sr-only" htmlFor={`${id}-value`}>{name} 재직기간</label>
            <input id={`${id}-value`} className="input target-rule__num" type="number" min={0} step={1} disabled={disabled}
              value={rule.value ?? ''} onChange={(e) => onChange({ ...rule, value: e.target.value === '' ? undefined : Number(e.target.value) })} />
            <label className="sr-only" htmlFor={`${id}-unit`}>{name} 단위</label>
            <select id={`${id}-unit`} className="input" value={rule.unit ?? 'YEAR'} disabled={disabled}
              onChange={(e) => onChange({ ...rule, unit: e.target.value as TenureUnit })}>
              {(Object.keys(TENURE_UNIT_LABEL) as TenureUnit[]).map((u) => <option key={u} value={u}>{TENURE_UNIT_LABEL[u]}</option>)}
            </select>
            <label className="sr-only" htmlFor={`${id}-op`}>{name} 비교</label>
            <select id={`${id}-op`} className="input" value={rule.op} disabled={disabled}
              onChange={(e) => onChange({ ...rule, op: e.target.value as 'GTE' | 'LT' })}>
              {(['GTE', 'LT'] as const).map((o) => <option key={o} value={o}>{TENURE_OP_LABEL[o]}</option>)}
            </select>
          </>
        ) : (
          <>
            <label className="sr-only" htmlFor={`${id}-op`}>{name} 비교</label>
            <select id={`${id}-op`} className="input" value={rule.op} disabled={disabled}
              onChange={(e) => onChange({ ...rule, op: e.target.value as 'IN' | 'NOT_IN' })}>
              <option value="IN">다음 중 하나</option>
              <option value="NOT_IN">다음이 아님</option>
            </select>
          </>
        )}
        <button type="button" className="btn btn--ghost" aria-label={`${name} 지우기`} disabled={disabled} onClick={onRemove}>✕</button>
      </div>
      {rule.field === 'SITE' && (
        <SiteCodeInput id={`${id}-text`} values={values} disabled={disabled}
          onChange={(next) => onChange({ ...rule, values: next })} />
      )}
      {codeGroup && <CodeChecklist group={codeGroup} codes={codes} {...list} />}
      {rule.field === 'EMP_STATUS' && (
        <Checklist {...list} options={Object.entries(EMP_STATUS_LABEL).map(([value, label]) => ({ value, label }))} />
      )}
      {rule.field === 'DEPT' && (
        <Checklist {...list} options={depts.map((d) => ({ value: d.deptCode, label: d.name, depth: d.depth }))}>
          <label className="check">
            <input type="checkbox" disabled={disabled} checked={rule.includeChildren ?? false}
              onChange={(e) => onChange({ ...rule, includeChildren: e.target.checked })} />
            하위 조직 포함
          </label>
        </Checklist>
      )}
    </li>
  );
}

function EmpList({ title, ids, employees, onChange, disabled }: {
  title: string; ids: number[]; employees: EmployeeSummary[]; onChange: (ids: number[]) => void; disabled?: boolean;
}) {
  const id = useId();
  const [pick, setPick] = useState('');
  const byId = useMemo(() => new Map(employees.map((e) => [e.empId, e])), [employees]);
  const label = (empId: number) => { const e = byId.get(empId); return e ? `${e.name}(${e.empNo})` : `사원 ${empId}`; };
  return (
    <fieldset className="target-emps">
      <legend className="field__label">{title}</legend>
      <div className="target-rule__head">
        <label className="sr-only" htmlFor={id}>{title}에 넣을 사원</label>
        <select id={id} className="input" value={pick} disabled={disabled} onChange={(e) => setPick(e.target.value)}>
          <option value="">사원 고르기</option>
          {employees.filter((e) => !ids.includes(e.empId)).map((e) => (
            <option key={e.empId} value={e.empId}>{e.name}({e.empNo})</option>
          ))}
        </select>
        <button type="button" className="btn btn--ghost" disabled={disabled || pick === ''}
          onClick={() => { onChange([...ids, Number(pick)]); setPick(''); }}>{title}에 추가</button>
      </div>
      {ids.length > 0 && (
        <ul className="target-emps__list">
          {ids.map((empId) => (
            <li key={empId}>
              {label(empId)}
              <button type="button" className="btn btn--ghost" aria-label={`${title}에서 ${label(empId)} 빼기`} disabled={disabled}
                onClick={() => onChange(ids.filter((x) => x !== empId))}>✕</button>
            </li>
          ))}
        </ul>
      )}
    </fieldset>
  );
}

export function TargetRuleEditor({
  value, onChange, date, api = defaultTargetApi, orgApi = defaultOrgApi, codeApi = defaultCodeApi, disabled,
}: TargetRuleEditorProps) {
  const [depts, setDepts] = useState<FlatDept[]>([]);
  const [employees, setEmployees] = useState<EmployeeSummary[]>([]);
  const [preview, setPreview] = useState<TargetPreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const fieldRefs = useRef(new Map<string, HTMLSelectElement>());
  const addGroupRef = useRef<HTMLButtonElement>(null);
  const pendingFocus = useRef<string | null>(null);
  const previewRequest = useRef(0);

  useEffect(() => {
    let alive = true;
    orgApi.tree(date).then((t) => { if (alive) setDepts(flattenDepts(t.roots)); }, () => { if (alive) setDepts([]); });
    orgApi.employees().then(
      (l) => { if (alive) setEmployees(l.filter((e) => e.hireDate <= date && (e.retireDate === null || e.retireDate >= date))); },
      () => { if (alive) setEmployees([]); },
    );
    return () => { alive = false; };
  }, [orgApi, date]);

  // 조건·기준일이 바뀌면 이전 미리보기는 맞지 않으므로 지운다.
  useEffect(() => {
    previewRequest.current += 1;
    setPreview(null);
    setError(null);
    setBusy(false);
  }, [value, date]);

  useEffect(() => {
    const key = pendingFocus.current;
    if (key === null) return;
    pendingFocus.current = null;
    if (key === 'add-group') addGroupRef.current?.focus();
    else fieldRefs.current.get(key)?.focus();
  });

  const setGroups = (groups: TargetRule['groups'], focus: string | null) => {
    pendingFocus.current = focus;
    onChange({ ...value, groups });
  };
  const addGroup = () => setGroups([...value.groups, { rules: [newRule('EMPLOYMENT_TYPE')] }], `${value.groups.length}-0`);
  const addRule = (gi: number) => setGroups(
    value.groups.map((g, i) => (i === gi ? { rules: [...g.rules, newRule('EMPLOYMENT_TYPE')] } : g)), `${gi}-${value.groups[gi].rules.length}`);
  const updateRule = (gi: number, ri: number, r: TargetRuleItem) => setGroups(
    value.groups.map((g, i) => (i === gi ? { rules: g.rules.map((x, j) => (j === ri ? r : x)) } : g)), null);
  const removeGroup = (gi: number) => {
    const groups = value.groups.filter((_, i) => i !== gi);
    setGroups(groups, gi > 0 ? `${gi - 1}-0` : groups.length > 0 ? '0-0' : 'add-group');
  };
  const removeRule = (gi: number, ri: number) => {
    const rules = value.groups[gi].rules.filter((_, j) => j !== ri);
    if (rules.length === 0) { removeGroup(gi); return; }
    setGroups(value.groups.map((g, i) => (i === gi ? { rules } : g)), `${gi}-${Math.max(0, ri - 1)}`);
  };

  const runPreview = async () => {
    const msg = validateTargetRule(value);
    if (msg) { setError(msg); setPreview(null); return; }
    const request = ++previewRequest.current;
    setBusy(true);
    setError(null);
    try {
      const result = await api.preview(value, date);
      if (request === previewRequest.current) setPreview(result);
    } catch (e) {
      if (request === previewRequest.current) setError(e instanceof Error ? e.message : '미리보기를 불러오지 못했어요');
    } finally {
      if (request === previewRequest.current) setBusy(false);
    }
  };

  return (
    <section className="target-editor" aria-label="대상자 조건">
      {value.groups.length === 0 && <p className="muted">조건이 없으면 기준일의 법인 전체 재직자가 대상이에요.</p>}
      {value.groups.map((g, gi) => (
        <fieldset key={gi} className="target-group">
          <legend>{gi === 0 ? '조건 묶음 1' : `또는 조건 묶음 ${gi + 1}`}</legend>
          <p className="muted">이 묶음의 조건을 모두 만족하는 사원</p>
          <ol className="target-group__rules">
            {g.rules.map((r, ri) => (
              <RuleRow key={ri} rule={r} index={ri} groupIndex={gi} depts={depts} codes={codeApi} disabled={disabled}
                fieldRef={(el) => { const k = `${gi}-${ri}`; if (el) fieldRefs.current.set(k, el); else fieldRefs.current.delete(k); }}
                onChange={(nr) => updateRule(gi, ri, nr)} onRemove={() => removeRule(gi, ri)} />
            ))}
          </ol>
          <div className="target-group__actions">
            <button type="button" className="btn btn--ghost" disabled={disabled} onClick={() => addRule(gi)}>그리고 조건 추가</button>
            <button type="button" className="btn btn--ghost" disabled={disabled} onClick={() => removeGroup(gi)}
              aria-label={`조건 묶음 ${gi + 1} 지우기`}>묶음 지우기</button>
          </div>
        </fieldset>
      ))}
      <button ref={addGroupRef} type="button" className="btn btn--ghost" disabled={disabled} onClick={addGroup}>
        {value.groups.length === 0 ? '조건 묶음 추가' : '또는 조건 묶음 추가'}
      </button>

      <EmpList title="항상 포함" ids={value.include} employees={employees} disabled={disabled}
        onChange={(include) => onChange({ ...value, include, exclude: value.exclude.filter((x) => !include.includes(x)) })} />
      <EmpList title="항상 제외" ids={value.exclude} employees={employees} disabled={disabled}
        onChange={(exclude) => onChange({ ...value, exclude, include: value.include.filter((x) => !exclude.includes(x)) })} />

      <div className="target-preview">
        <button type="button" className="btn btn--primary" disabled={busy} onClick={runPreview}>
          {busy ? '확인 중…' : `${date} 기준 대상자 미리보기`}
        </button>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <div aria-live="polite">
          {preview && (
            <>
              <p><strong>{preview.count.toLocaleString('ko-KR')}명</strong>이 대상이에요({preview.date} 기준).</p>
              {preview.items === null
                ? <p className="muted">명단은 전체 사원 조회 권한이 있을 때만 보여요.</p>
                : preview.items.length > 0 && (
                  <ul className="target-preview__list">
                    {preview.items.map((e) => <li key={e.empId}>{e.name} · {e.empNo}{e.deptName ? ` · ${e.deptName}` : ''}</li>)}
                  </ul>
                )}
              {preview.items !== null && preview.count > preview.items.length && (
                <p className="muted">앞 {preview.items.length}명만 보여요.</p>
              )}
            </>
          )}
        </div>
      </div>
    </section>
  );
}
