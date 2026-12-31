/**
 * 대상자 조건 편집 공통 컴포넌트(#213, docs/common-parts-design.md 1장).
 * 조건 = 묶음(OR) 안 조건(AND) 두 단계, 개별 포함·제외, 기준일 미리보기(인원 수·명단).
 * 모든 설정 화면이 이 컴포넌트 하나를 쓴다(설계 1.5). 저장은 쓰는 화면이 value 를 받아 한다.
 *
 * 키보드: 모든 조작은 기본 button·select·input·checkbox 로만 한다(Tab·Space·Enter).
 * 조건·묶음을 추가하면 새 조건의 항목 선택으로, 지우면 바로 앞 조건(없으면 "묶음 추가")으로 초점을 옮긴다.
 */
import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { codeApi as defaultCodeApi, type CodeApi } from '../api/codes';
import { employeeSearchApi as defaultSearchApi, type EmployeeSearchApi } from '../api/employeeSearch';
import { flattenDepts, type FlatDept } from '../api/employees';
import { orgApi as defaultOrgApi, type OrgApi } from '../api/org';
import { EmployeePicker } from './EmployeePicker';
import { OrgTreePicker } from './OrgTreePicker';
import {
  EMP_STATUS_LABEL, TARGET_CODE_GROUP, TARGET_FIELD_LABEL, TARGET_FIELDS, TENURE_UNIT_LABEL, targetRuleApi as defaultTargetApi,
  validateTargetRule, type SiteOption, type TargetField, type TargetPreview, type TargetRule, type TargetRuleApi, type TargetRuleItem, type TenureUnit,
} from '../api/targetRules';
import { useCodes } from '../hooks/useCodes';
import { ToggleLine } from './ui';

export interface TargetRuleEditorProps {
  value: TargetRule;
  onChange: (next: TargetRule) => void;
  /** 미리보기 기준일(YYYY-MM-DD). 쓰는 쪽이 정한다(설계 1.3). */
  date: string;
  api?: TargetRuleApi;
  orgApi?: OrgApi;
  codeApi?: CodeApi;
  /** 개별 포함·제외 사원 검색(#393, 서버에서 50명씩). */
  searchApi?: EmployeeSearchApi;
  groupsOnly?: boolean;
  disabled?: boolean;
}

/** 미리보기 명단을 한 번에 받는 수. 더 보기로 이어 받는다. */
const PREVIEW_PAGE = 50;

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

/** 이보다 길면 검색 칸을 붙이고 상자 안에서만 스크롤한다(사원·조직이 많아도 화면이 길어지지 않게). */
const LONG_LIST = 12;
const matches = (text: string, q: string) => text.toLowerCase().includes(q.trim().toLowerCase());

function Checklist({ name, options, values, disabled, onToggle, children }: ChecklistProps & { options: Option[] }) {
  const [q, setQ] = useState('');
  const long = options.length > LONG_LIST;
  const shown = long && q.trim() ? options.filter((o) => matches(o.label, q)) : options;
  return (
    <fieldset className="target-rule__values">
      <legend className="sr-only">{name} 값</legend>
      {options.length === 0 && <p className="muted">고를 수 있는 값이 없어요</p>}
      {long && (
        <div className="target-rule__find">
          <input className="input" type="search" placeholder="이름으로 찾기" aria-label={`${name} 값 찾기`} value={q} onChange={(e) => setQ(e.target.value)} />
          <span className="muted sm nowrap">{values.length}개 고름</span>
        </div>
      )}
      <div className={long ? 'target-rule__options list-box' : 'target-rule__options'}>
        {shown.map((o) => (
          <label key={o.value} className="check" style={o.depth ? { paddingLeft: o.depth * 16 } : undefined}>
            <input type="checkbox" disabled={disabled} checked={values.includes(o.value)} onChange={(e) => onToggle(o.value, e.target.checked)} />
            {o.label}
          </label>
        ))}
        {long && shown.length === 0 && <p className="muted">찾는 값이 없어요</p>}
      </div>
      {children}
    </fieldset>
  );
}

/** 공통코드 항목의 값 목록(사용 중인 코드만). */
function CodeChecklist({ group, codes, ...rest }: ChecklistProps & { group: string; codes: CodeApi }) {
  const { codes: list } = useCodes(group, codes);
  return <Checklist {...rest} options={list.map((c) => ({ value: c.code, label: c.name }))} />;
}

/** 사업장 선택(목록에서 고름). 목록에 없는 코드(사용 중지 등)가 이미 들어 있으면 그대로 보여 줘서 뺄 수 있게 한다. */
function siteOptions(sites: SiteOption[], values: string[]): Option[] {
  const known = new Set(sites.map((x) => x.code));
  return [
    ...sites.map((x) => ({ value: x.code, label: `${x.name} (${x.code})` })),
    ...values.filter((v) => !known.has(v)).map((v) => ({ value: v, label: `${v} (목록에 없음)` })),
  ];
}

function RuleRow({ rule, index, groupIndex, depts, sites, codes, disabled, onChange, onRemove, fieldRef }: {
  rule: TargetRuleItem; index: number; groupIndex: number; depts: FlatDept[]; sites: SiteOption[]; codes: CodeApi; disabled?: boolean;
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
      {rule.field === 'SITE' && <Checklist {...list} options={siteOptions(sites, values)} />}
      {codeGroup && <CodeChecklist group={codeGroup} codes={codes} {...list} />}
      {rule.field === 'EMP_STATUS' && (
        <Checklist {...list} options={Object.entries(EMP_STATUS_LABEL).map(([value, label]) => ({ value, label }))} />
      )}
      {rule.field === 'DEPT' && (
        <OrgTreePicker label={`${name} 조직`} depts={depts} values={values} disabled={disabled} onToggle={list.onToggle}>
          <ToggleLine checked={rule.includeChildren ?? false} onChange={(v) => onChange({ ...rule, includeChildren: v })} label="하위 조직 포함" disabled={disabled} />
        </OrgTreePicker>
      )}
    </li>
  );
}

/** 개별 포함·제외. 기준일까지 입사한 사람을 퇴직자까지 찾는다(기준일 전에 퇴직한 사원도 넣거나 뺄 수 있게). */
function EmpList({ title, ids, date, api, onChange, disabled }: {
  title: string; ids: number[]; date: string; api: EmployeeSearchApi; onChange: (ids: number[]) => void; disabled?: boolean;
}) {
  return (
    <fieldset className="target-emps">
      <legend className="field__label">{title}{ids.length > 0 && ` ${ids.length}명`}</legend>
      <EmployeePicker label={title} value={ids} onChange={onChange} hiredBy={date} includeRetired api={api} disabled={disabled} />
    </fieldset>
  );
}

export function TargetRuleEditor({
  value, onChange, date, api = defaultTargetApi, orgApi = defaultOrgApi, codeApi = defaultCodeApi, searchApi = defaultSearchApi, disabled, groupsOnly,
}: TargetRuleEditorProps) {
  const [depts, setDepts] = useState<FlatDept[]>([]);
  const [sites, setSites] = useState<SiteOption[]>([]);
  const [preview, setPreview] = useState<TargetPreview | null>(null);
  const [previewQ, setPreviewQ] = useState('');
  /** 지금 보이는 명단에 실제로 적용된 검색어. 더 보기는 입력 중인 previewQ 가 아니라 이 값으로 이어 받는다. */
  const [appliedQ, setAppliedQ] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const fieldRefs = useRef(new Map<string, HTMLSelectElement>());
  const addGroupRef = useRef<HTMLButtonElement>(null);
  const pendingFocus = useRef<string | null>(null);
  const previewRequest = useRef(0);

  useEffect(() => {
    let alive = true;
    orgApi.tree(date).then((t) => { if (alive) setDepts(flattenDepts(t.roots)); }, () => { if (alive) setDepts([]); });
    return () => { alive = false; };
  }, [orgApi, date]);

  useEffect(() => {
    let alive = true;
    api.sites?.().then((l) => { if (alive) setSites(l); }, () => { if (alive) setSites([]); });
    return () => { alive = false; };
  }, [api]);

  // 조건·기준일이 바뀌면 이전 미리보기는 맞지 않으므로 지운다.
  useEffect(() => {
    previewRequest.current += 1;
    setPreview(null);
    setPreviewQ('');
    setAppliedQ('');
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

  /** page 0 이면 명단을 새로 받고, 아니면(더 보기) 뒤에 붙인다. q 는 명단 안 이름·사번 검색(#393). */
  const runPreview = async (page = 0, q = '') => {
    const msg = validateTargetRule(value);
    if (msg) { setError(msg); setPreview(null); return; }
    const request = ++previewRequest.current;
    setBusy(true);
    setError(null);
    try {
      const result = page === 0 && !q.trim() ? await api.preview(value, date) : await api.preview(value, date, page, PREVIEW_PAGE, q);
      if (request !== previewRequest.current) return;
      if (page === 0) setAppliedQ(q);
      setPreview((prev) => (page === 0 || !prev?.items || !result.items ? result : { ...result, items: [...prev.items, ...result.items] }));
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
              <RuleRow key={ri} rule={r} index={ri} groupIndex={gi} depts={depts} sites={sites} codes={codeApi} disabled={disabled}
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

      {!groupsOnly && <>
      <EmpList title="항상 포함" ids={value.include} date={date} api={searchApi} disabled={disabled}
        onChange={(include) => onChange({ ...value, include, exclude: value.exclude.filter((x) => !include.includes(x)) })} />
      <EmpList title="항상 제외" ids={value.exclude} date={date} api={searchApi} disabled={disabled}
        onChange={(exclude) => onChange({ ...value, exclude, include: value.include.filter((x) => !exclude.includes(x)) })} />

      </>}
      <div className="target-preview">
        <button type="button" className="btn btn--primary" disabled={busy} onClick={() => { setPreviewQ(''); void runPreview(); }}>
          {busy && !preview ? '확인 중…' : `${date} 기준 대상자 미리보기`}
        </button>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <div aria-live="polite">
          {preview && (
            <p><strong>{preview.count.toLocaleString('ko-KR')}명</strong>이 대상이에요({preview.date} 기준).</p>
          )}
        </div>
        {preview && (preview.items === null
          ? <p className="muted">명단은 전체 사원 조회 권한이 있을 때만 보여요.</p>
          : (
            <>
              {(preview.count > LONG_LIST || previewQ || appliedQ) && (
                <div className="target-rule__find">
                  <input className="input" type="search" placeholder="이름·사번으로 찾기 (Enter)" aria-label="대상자 명단 찾기" value={previewQ}
                    onChange={(e) => setPreviewQ(e.target.value)}
                    onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); void runPreview(0, previewQ); } }} />
                  <button type="button" className="btn btn--ghost" disabled={busy} onClick={() => { void runPreview(0, previewQ); }}>찾기</button>
                </div>
              )}
              {preview.items.length > 0
                ? (
                  <ul className={preview.items.length > LONG_LIST ? 'target-preview__list list-box' : 'target-preview__list'}>
                    {preview.items.map((e) => <li key={e.empId}>{e.name} · {e.empNo}{e.deptName ? ` · ${e.deptName}` : ''}</li>)}
                  </ul>
                )
                : appliedQ.trim() !== '' && <p className="muted">찾는 대상자가 없어요</p>}
              {(preview.matched ?? preview.count) > preview.items.length && (
                <button type="button" className="btn btn--ghost target-preview__more" disabled={busy}
                  onClick={() => { void runPreview(Math.ceil(preview.items!.length / PREVIEW_PAGE), appliedQ); }}>
                  더 보기 ({preview.items.length.toLocaleString('ko-KR')}/{(preview.matched ?? preview.count).toLocaleString('ko-KR')}명)
                </button>
              )}
            </>
          ))}
      </div>
    </section>
  );
}
