import { useEffect, useId, useRef, useState, type DragEvent } from 'react';
import { LuArrowDown, LuArrowUp, LuGripVertical, LuRefreshCw, LuShieldAlert, LuTrash2 } from 'react-icons/lu';
import type { CodeApi } from '../api/codes';
import {
  ACCOUNT_FIELDS, WITHHOLDING_FIELDS, AMOUNT_SOURCE_LABEL, emptyField, EMPTY_TARGET_RULE, FIELD_TYPE_LABEL, FIELD_TYPES, formApi as defaultFormApi, formVariable, LIMIT_PERIOD_LABEL, MONTH_RULE_LABEL, payrollLinkWarning,
  type AmountSource, type FieldType, type FormApi, type FormCondition, type FormField, type FormLimitRule, type FormView, type LimitPeriod, type ManagedRequest, type MonthRule,
  type PayDirection, type PayItemOption, type PayrollLinkRule, type RequestTypeView, type VersionView,
} from '../api/forms';
import { shortDateTime } from '../api/overtime';
import { FORM_STATUS_LABEL, STATUS_TONE } from './FormRequestsPage';
import type { TargetRule, TargetRuleApi } from '../api/targetRules';
import type { OrgApi } from '../api/org';
import { FormFieldsInput } from '../components/FormFields';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import { ApprovalLine } from '../components/ApprovalLine';
import { Actions, Badge, Card, CardHead, DateField, PageHead, ToggleLine } from '../components/ui';
import { seoulToday } from '../lib/orgTree';
import { canManageForms, canScreen, moduleEnabled } from '../nav';
import { useData } from '../state/store';

/**
 * 전자결재 > 신청서 양식 관리(#218, docs/common-parts-design.md 4장). 관리자·인사(CODE_WRITE, 서버 `/api/forms` 와 같은 권한)가
 * 칸을 끌어 놓아 양식을 만들고, 미리보기로 사원 화면을 확인한 뒤 버전으로 게시하고, 결재선(CUSTOM:양식 키)을 연결한다.
 * 게시한 버전은 고치지 않는다(4.5) — 칸을 바꾸면 새 버전으로 게시한다. 승인 후 연계는 '없음' 또는 '급여'(#298).
 */
export function FormBuilderPage() {
  const { me } = useData();
  // 화면 권한(#250, forms)이 단일 기준. 서버 screens 가 없을 때(데모·이전 서버)만 예전 CODE_WRITE 검사(설계 4장).
  const fallback = canManageForms(me.permissions);
  if (!canScreen(me.screens, 'forms', 'VIEW', fallback)) {
    return (
      <>
        <PageHead title="신청서 양식 관리" />
        <Card i={1}><CardHead title="볼 수 있는 권한이 없어요" sub="신청서 양식 관리 화면 권한이 필요해요" right={<LuShieldAlert className="muted" />} /></Card>
      </>
    );
  }
  return <FormBuilder payrollEnabled={moduleEnabled('payroll', me.modules) && !me.readOnlyModules?.payroll} canWrite={canScreen(me.screens, 'forms', 'WRITE', fallback)} />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const FIELD_KEY = /^[a-z][A-Za-z0-9_]{0,29}$/;
const DND_TYPE = 'application/x-glass-field-type';
const DND_INDEX = 'application/x-glass-field-index';
/** 서버가 칸을 고정하는 기준정보 변경형 양식(#512). */
type FixedKind = 'PAY_ACCOUNT' | 'PAY_WITHHOLDING';
const FIXED_FIELDS: Record<FixedKind, FormField[]> = { PAY_ACCOUNT: ACCOUNT_FIELDS, PAY_WITHHOLDING: WITHHOLDING_FIELDS };
const fixedKind = (t: string | null | undefined): FixedKind | null => (t === 'PAY_ACCOUNT' || t === 'PAY_WITHHOLDING' ? t : null);

/**
 * 기본 신청(휴가·연장근로·근태 정정 등)의 결재선(2026-12-27). 사용자 양식(CUSTOM:키)은 아래 양식 편집에서 정한다.
 * 결재선이 없으면 그 신청은 올릴 수 없다(서버 "관리자에게 결재선 설정을 요청해 주세요").
 */
function BuiltinApprovalLines({ api, today, canWrite }: { api: FormApi; today: string; canWrite: boolean }) {
  const [types, setTypes] = useState<RequestTypeView[] | null>(null);
  const [type, setType] = useState('');
  useEffect(() => {
    if (!api.requestTypes) { setTypes([]); return; }
    let alive = true;
    api.requestTypes().then((l) => {
      if (!alive) return;
      const builtin = l.filter((t) => !t.requestType.startsWith('CUSTOM:'));
      setTypes(builtin);
      setType((cur) => cur || builtin[0]?.requestType || '');
    }, () => { if (alive) setTypes([]); });
    return () => { alive = false; };
  }, [api]);
  if (!types || types.length === 0) return null;
  return (
    <>
      <Card i={7}>
        <CardHead title="기본 신청 결재선" sub="휴가·연장근로·근태 정정 같은 기본 신청의 결재선이에요. 결재선이 없는 신청은 사원이 올릴 수 없어요. 사용자 양식의 결재선은 위 양식 편집에서 정해요" />
        <div className="seg seg--scroll" role="tablist" aria-label="신청 유형">
          {types.map((t) => (
            <button key={t.requestType} type="button" role="tab" aria-selected={t.requestType === type}
              onClick={() => setType(t.requestType)}>{t.label}</button>
          ))}
        </div>
      </Card>
      {type && <ApprovalLine key={type} api={api} requestType={type} today={today} canWrite={canWrite} title={`${types.find((t) => t.requestType === type)?.label ?? type} 결재선`} i={8} />}
    </>
  );
}

/** 게시 전 화면 검사(서버가 다시 검사한다). */
export function checkFields(fields: FormField[]): string | null {
  if (!fields.length) return '칸을 하나 이상 넣어 주세요';
  const keys = new Set<string>();
  for (const f of fields) {
    if (!FIELD_KEY.test(f.key)) return `칸 키 '${f.key}' 는 영문 소문자로 시작하는 30자 이내 영문·숫자·_ 여야 해요`;
    if (keys.has(f.key)) return `칸 키 '${f.key}' 가 겹쳐요`;
    if (!f.label.trim()) return `'${f.key}' 칸의 이름을 적어 주세요`;
    if (f.type === 'SELECT' && !f.options?.length && !f.codeGroup) return `'${f.label}' 칸의 선택지나 공통코드 그룹을 넣어 주세요`;
    for (const c of [...(f.showIf ?? []), ...(f.requiredIf ?? [])]) {
      if (!keys.has(c.field)) return `'${f.label}' 칸의 조건은 앞쪽 칸만 쓸 수 있어요`;
    }
    keys.add(f.key);
  }
  return null;
}

/** canWrite = 양식 만들기·설정 저장·버전 게시·결재선 저장(forms 화면 저장). 버튼 표시용이며 서버가 다시 막는다. */
export function FormBuilder({ api = defaultFormApi, codeApi, orgApi, targetApi, today = seoulToday(), payrollEnabled = true, canWrite = true }: {
  api?: FormApi; codeApi?: CodeApi; orgApi?: OrgApi; targetApi?: TargetRuleApi; today?: string; payrollEnabled?: boolean; canWrite?: boolean;
}) {
  const [forms, setForms] = useState<FormView[] | null>(null);
  const [selected, setSelected] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [formKey, setFormKey] = useState('');
  const [name, setName] = useState('');
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.forms().then((l) => { if (alive) { setForms(l); setSelected((s) => s ?? l[0]?.formId ?? null); } },
      (e: unknown) => { if (alive) { setForms([]); setError(errorOf(e, '양식을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, reload]);

  const create = async () => {
    setError(null);
    try {
      const f = await api.create({ formKey: formKey.trim(), name: name.trim(), target: null });
      setFormKey(''); setName(''); setSelected(f.formId); setReload((n) => n + 1);
    } catch (e) { setError(errorOf(e, '양식을 만들지 못했어요')); }
  };
  const form = forms?.find((f) => f.formId === selected) ?? null;

  return (
    <>
      <PageHead title="신청서 양식 관리" sub="칸을 끌어 놓아 신청서를 만들고, 게시하면 사원 '신청서' 화면에 나타나요" />
      <Card i={1}>
        <CardHead title="양식" />
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {forms === null ? <p className="muted">불러오는 중…</p> : (
          <ul className="form-list btn-row">
            {forms.map((f) => (
              <li key={f.formId}>
                <button type="button" className="glass pill" aria-pressed={f.formId === selected} onClick={() => setSelected(f.formId)}>
                  {f.name} {!f.use && <Badge>사용 안 함</Badge>} {!f.currentVersion && <Badge tone="amber">게시 전</Badge>}
                </button>
              </li>
            ))}
          </ul>
        )}
        {canWrite && <div className="toolbar">
          <label className="field"><span className="field__label">양식 키(결재선 유형, 바꿀 수 없음)</span>
            <input className="input" placeholder="예: CONDOLENCE" maxLength={20} value={formKey} onChange={(e) => setFormKey(e.target.value.toUpperCase())} />
          </label>
          <label className="field"><span className="field__label">양식 이름</span>
            <input className="input" maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <Actions primary={<button type="button" className="glass pill" disabled={!formKey.trim() || !name.trim()} onClick={() => void create()}>새 양식</button>} />
        </div>}
      </Card>
      {form && <FormEditor payrollEnabled={payrollEnabled} key={form.formId} form={form} api={api} canWrite={canWrite} codeApi={codeApi} orgApi={orgApi} targetApi={targetApi} today={today} onSaved={() => setReload((n) => n + 1)} />}
      <BuiltinApprovalLines api={api} today={today} canWrite={canWrite} />
    </>
  );
}

function FormEditor({ payrollEnabled, form, api, codeApi, orgApi, targetApi, today, onSaved, canWrite }: {
  payrollEnabled: boolean; form: FormView; api: FormApi; codeApi?: CodeApi; orgApi?: OrgApi; targetApi?: TargetRuleApi; today: string; onSaved: () => void; canWrite: boolean;
}) {
  const [name, setName] = useState(form.name);
  const [use, setUse] = useState(form.use);
  const [target, setTarget] = useState<TargetRule>(form.target ?? EMPTY_TARGET_RULE);
  const [limit, setLimit] = useState<FormLimitRule | null>(form.limit ?? null);
  const [fields, setFields] = useState<FormField[]>(fixedKind(form.currentVersion?.linkType) ? [] : form.currentVersion?.fields ?? []);
  const [picked, setPicked] = useState<number | null>(null);
  const [preview, setPreview] = useState<Record<string, unknown>>({});
  const startLabel = useRef<HTMLLabelElement>(null);
  const [from, setFrom] = useState(today);
  const [versions, setVersions] = useState<VersionView[]>([]);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  /** 끌고 있는 동안 놓을 자리(칸 번호, 맨 끝은 fields.length). 표시만 하고 동작은 onDrop 이 정한다. */
  const [dropAt, setDropAt] = useState<number | null>(null);
  const [link, setLink] = useState<PayrollLinkRule | null>(form.currentVersion?.payrollLink ?? null);
  /** 서버가 칸을 정하는 기준정보 변경형 양식(#512). null 이면 일반 양식. */
  const [fixed, setFixed] = useState<FixedKind | null>(fixedKind(form.currentVersion?.linkType));
  const account = fixed === 'PAY_ACCOUNT';
  const [payItems, setPayItems] = useState<PayItemOption[]>([]);
  const pickFixed = (kind: FixedKind, on: boolean) => { setFixed(on ? kind : null); setPreview({}); };

  useEffect(() => {
    let alive = true;
    api.versions(form.formId).then((v) => {
      if (!alive) return;
      setVersions(v);
      // 게시 전 양식은 가장 최근 버전(앞으로 적용될 것)을 편집 시작점으로 쓴다.
      if (!form.currentVersion && v[0]) { setFixed(fixedKind(v[0].linkType)); setFields(fixedKind(v[0].linkType) ? [] : v[0].fields); setLink(v[0].payrollLink ?? null); }
    }, () => { if (alive) setVersions([]); });
    return () => { alive = false; };
  }, [api, form.formId, form.currentVersion]);

  useEffect(() => {
    if (!payrollEnabled) return;
    let alive = true;
    api.payItems().then((l) => { if (alive) setPayItems(l); }, () => { if (alive) setPayItems([]); });
    return () => { alive = false; };
  }, [api, payrollEnabled]);
  const linkWarning = payrollEnabled && !fixed ? payrollLinkWarning(link, fields, payItems) : null;

  const run = async (job: () => Promise<string>, fallback: string) => {
    setBusy(true); setMsg(null);
    try { setMsg({ ok: true, text: await job() }); onSaved(); } catch (e) { setMsg({ ok: false, text: errorOf(e, fallback) }); } finally { setBusy(false); }
  };
  const saveSettings = () => run(async () => {
    await api.update(form.formId, { name, use, target: target.groups.length || target.include.length || target.exclude.length ? target : null, limit });
    return '양식 설정을 저장했어요';
  }, '저장하지 못했어요');
  const publish = () => {
    const input = startLabel.current?.control;
    if (!(input instanceof HTMLInputElement) || !input.reportValidity() || !from) return;
    const err = fixed ? null : checkFields(fields);
    if (err) { setMsg({ ok: false, text: err }); return; }
    if (linkWarning) { setMsg({ ok: false, text: linkWarning }); return; }
    void run(async () => {
      const v = await api.createVersion(form.formId, fixed
        ? { effectiveFrom: from, fields: FIXED_FIELDS[fixed], linkType: fixed }
        : link
        ? { effectiveFrom: from, fields, linkType: 'PAYROLL', payrollLink: link }
        : { effectiveFrom: from, fields, linkType: 'NONE' });
      setVersions((l) => [v, ...l]);
      return `${v.versionNo}번째 버전을 ${v.effectiveFrom}부터 쓰도록 게시했어요`;
    }, '게시하지 못했어요');
  };

  // ---- 끌어 놓기: 칸 종류를 목록에 놓으면 추가, 목록 안 칸을 놓으면 그 자리로 옮긴다. 키보드는 위·아래 단추. ----
  const insertAt = (at: number, f: FormField) => { setFields((l) => [...l.slice(0, at), f, ...l.slice(at)]); setPicked(at); };
  const move = (fromIdx: number, to: number) => setFields((l) => {
    if (to < 0 || to > l.length || fromIdx === to) return l;
    const next = [...l];
    const [f] = next.splice(fromIdx, 1);
    next.splice(to > fromIdx ? to - 1 : to, 0, f);
    setPicked(to > fromIdx ? to - 1 : to);
    return next;
  });
  const onDragOver = (e: DragEvent, at: number) => {
    e.preventDefault();
    e.stopPropagation();
    if (dropAt !== at) setDropAt(at);
  };
  const onDrop = (e: DragEvent, at: number) => {
    e.preventDefault();
    e.stopPropagation();
    setDropAt(null);
    const type = e.dataTransfer.getData(DND_TYPE) as FieldType;
    const idx = e.dataTransfer.getData(DND_INDEX);
    if (type && FIELD_TYPES.includes(type)) insertAt(at, emptyField(type, fields.map((f) => f.key)));
    else if (idx !== '') move(Number(idx), at);
  };
  const update = (i: number, patch: Partial<FormField>) => setFields((l) => l.map((f, j) => (j === i ? { ...f, ...patch } : f)));
  const remove = (i: number) => { setFields((l) => l.filter((_, j) => j !== i)); setPicked(null); };
  const cur = picked !== null ? fields[picked] : undefined;

  return (
    <>
      <Card i={2}>
        <CardHead title={`${form.name} — 설정`} sub={`결재 유형 ${form.requestType}`} />
        <div className="form-stack">
          <label className="field"><span className="field__label">양식 이름</span>
            <input className="input" maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <ToggleLine checked={use} onChange={setUse} label="사원에게 보이기(사용)" />
          <h4 className="subhead">사용 대상자(조건이 없으면 법인 전원, 신청일 기준)</h4>
          <TargetRuleEditor value={target} onChange={setTarget} date={today} api={targetApi} orgApi={orgApi} codeApi={codeApi} />
          <h4 className="subhead">신청 한도(진행 중·승인 건을 세고 반려·회수 건은 빼요)</h4>
          <LimitEditor value={limit} onChange={setLimit} fields={fields} />
          {canWrite && <Actions primary={<button type="button" className="glass pill" disabled={busy || !name.trim()} onClick={() => void saveSettings()}>설정 저장</button>} />}
        </div>
      </Card>

      <Card i={3}>
        <CardHead title="칸 구성" sub={account ? '은행·계좌번호·예금주·적용 시작일은 모두 필수예요'
          : fixed ? '원천징수 비율·적용 시작일은 모두 필수예요'
          : '왼쪽 칸 종류를 오른쪽 목록으로 끌어 놓거나 눌러서 추가해요. 칸을 끌어 순서를 바꿔요'} />
        {payrollEnabled && <ToggleLine checked={account} onChange={(next) => pickFixed('PAY_ACCOUNT', next)}
          label="지급 계좌 변경 양식" />}
        {payrollEnabled && <ToggleLine checked={fixed === 'PAY_WITHHOLDING'} onChange={(next) => pickFixed('PAY_WITHHOLDING', next)}
          label="원천징수 비율 변경 양식" />}
        {fixed ? <p className="muted">{account ? '최종 승인되면 사원 급여 정보에 반영해요. 계좌번호는 암호화하고 끝 네 자리만 보여요.'
          : '최종 승인되면 공제대상 가족 수는 그대로 두고 비율만 바꿔 반영해요. 비율 선택지는 적용 시작일의 법령 기준값으로 정하고, 같은 해에는 한 번만 바꿀 수 있어요. 적용 시작일은 신청일 다음 날 이후만 받아요.'}</p> :
        <div className="form-builder">
          <ul className="form-builder__palette" aria-label="칸 종류">
            {FIELD_TYPES.map((t) => (
              <li key={t}>
                <button type="button" className="glass pill" draggable
                  onDragStart={(e) => { e.dataTransfer.setData(DND_TYPE, t); e.dataTransfer.effectAllowed = 'copy'; }}
                  onClick={() => insertAt(fields.length, emptyField(t, fields.map((f) => f.key)))}>
                  + {FIELD_TYPE_LABEL[t]}
                </button>
              </li>
            ))}
          </ul>
          <ol className={dropAt === fields.length ? 'form-builder__fields is-drop-end' : 'form-builder__fields'} aria-label="양식 칸" data-testid="field-list"
            onDragOver={(e) => onDragOver(e, fields.length)}
            onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDropAt(null); }}
            onDrop={(e) => onDrop(e, fields.length)}>
            {fields.length === 0 && <li className="form-builder__empty muted">여기에 칸을 끌어 놓으세요</li>}
            {fields.map((f, i) => (
              <li key={`${f.key}-${i}`} draggable data-index={i}
                className={['glass form-builder__row', i === picked && 'is-active', dropAt === i && 'is-drop'].filter(Boolean).join(' ')}
                onDragStart={(e) => { e.dataTransfer.setData(DND_INDEX, String(i)); e.dataTransfer.effectAllowed = 'move'; }}
                onDragEnd={() => setDropAt(null)}
                onDragOver={(e) => onDragOver(e, i)} onDrop={(e) => onDrop(e, i)}>
                <LuGripVertical className="form-builder__grip" aria-hidden="true" />
                <button type="button" className="form-builder__pick" aria-pressed={i === picked} onClick={() => setPicked(i)}>
                  <span className="ellipsis">{f.label || '(이름 없음)'}</span> <span className="muted sm">{FIELD_TYPE_LABEL[f.type]}{f.required ? ' · 필수' : ''}{f.showIf?.length ? ' · 조건부' : ''}</span>
                </button>
                <span className="btn-row">
                  <button type="button" className="btn btn--ghost icon-only" aria-label={`${f.label} 위로`} disabled={i === 0} onClick={() => move(i, i - 1)}><LuArrowUp /></button>
                  <button type="button" className="btn btn--ghost icon-only" aria-label={`${f.label} 아래로`} disabled={i === fields.length - 1} onClick={() => move(i, i + 2)}><LuArrowDown /></button>
                  <button type="button" className="btn btn--ghost icon-only" aria-label={`${f.label} 삭제`} onClick={() => remove(i)}><LuTrash2 /></button>
                </span>
              </li>
            ))}
          </ol>
          {cur && picked !== null
            ? <FieldProps field={cur} before={fields.slice(0, picked)} onChange={(p) => update(picked, p)} />
            : <p className="form-builder__props muted">목록에서 칸을 고르면 여기서 설정해요</p>}
        </div>}
      </Card>

      <Card i={4}>
        <CardHead title="미리보기" sub="사원 신청 화면에 이렇게 보여요(여기서 넣은 값은 저장하지 않아요)" />
        <section aria-label="미리보기">
          {fixed === 'PAY_WITHHOLDING' && <p className="muted">원천징수 비율 선택 칸은 게시하면 법령 기준값으로 붙어요</p>}
          {fixed || fields.length ? <FormFieldsInput fields={fixed ? FIXED_FIELDS[fixed] : fields} values={preview} onChange={setPreview} codeApi={codeApi} /> : <p className="muted">칸이 없어요</p>}
        </section>
      </Card>

      <Card i={5}>
        <CardHead title="게시" sub="게시한 버전은 고칠 수 없어요. 지난 신청서는 그때 버전으로 보여요" />
        {payrollEnabled && !fixed && <div className="form-stack">
          <h4 className="subhead">승인 후 급여 연계(최종 승인되면 급여 입력 원장에 한 줄을 쌓아요. 과세 처리는 급여항목을 따라요)</h4>
          <PayrollLinkEditor value={link} onChange={setLink} fields={fields} items={payItems} />
          {linkWarning && <p className="badge badge--amber" role="alert">{linkWarning}</p>}
        </div>}
        {!payrollEnabled && (link || fixed) && canWrite && <div className="form-stack">
          <p className="muted">급여를 구독하지 않아 새 버전을 게시하려면 급여 연계를 해제해야 해요. 기존 버전의 연계는 유지돼요.</p>
          <Actions primary={<button type="button" className="glass pill" disabled={busy} onClick={() => { setLink(null); if (fixed) { setFixed(null); setFields([]); } }}>새 버전 급여 연계 해제</button>} />
        </div>}
        <div className="toolbar">
          <label ref={startLabel} className="field"><span className="field__label">적용 시작일</span>
            <DateField required min={today} value={from} onChange={setFrom} />
          </label>
          {canWrite && <Actions primary={<button type="button" className="glass pill" disabled={busy || (!payrollEnabled && (!!link || !!fixed))} onClick={publish}>새 버전 게시</button>} />}
        </div>
        {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
        <ul className="form-versions" aria-label="버전">
          {versions.map((v) => (
            <li key={v.versionId}>{v.versionNo}번째 버전 · {v.effectiveFrom}부터 · 칸 {v.fields.length}개{payrollEnabled && (v.linkType === 'PAY_ACCOUNT' ? ' · 지급 계좌 변경' : v.linkType === 'PAY_WITHHOLDING' ? ' · 원천징수 비율 변경' : v.linkType === 'PAYROLL' ? ' · 급여 연계' : ' · 연계 없음')}
              {form.currentVersion?.versionId === v.versionId && <> <Badge tone="green">지금 쓰는 버전</Badge></>}</li>
          ))}
        </ul>
      </Card>

      <ApprovalLine api={api} requestType={form.requestType} today={today} canWrite={canWrite} />

      <LinkedRequests api={api} formId={form.formId} canWrite={canWrite} />
    </>
  );
}

/** 선택지 'value=이름' 한 줄씩. */
const optionsText = (f: FormField) => (f.options ?? []).map((o) => `${o.value}=${o.label}`).join('\n');
const parseOptions = (s: string) => s.split('\n').map((l) => l.trim()).filter(Boolean).map((l) => {
  const [value, ...rest] = l.split('=');
  return { value: value.trim(), label: (rest.join('=') || value).trim() };
});
const numOrNull = (s: string) => (s === '' || !Number.isSafeInteger(Number(s)) ? null : Number(s));

const PER_FIELD_TYPES: FieldType[] = ['TEXT', 'SELECT', 'EMPLOYEE'];

/**
 * 양식 신청 한도(#294). 사내 복리후생 규정 값(횟수·금액)이고 법정 기준값이 아니다. 금액 칸은 금액(원) 칸, 기준 칸은 한 줄 글·선택·사원 칸만.
 * 칸은 지금 편집 중인 칸 구성에서 고른다(서버가 게시된 버전 칸과 다시 맞춰 본다).
 */
function LimitEditor({ value, onChange, fields }: { value: FormLimitRule | null; onChange: (v: FormLimitRule | null) => void; fields: FormField[] }) {
  const money = fields.filter((f) => f.type === 'MONEY');
  const per = fields.filter((f) => PER_FIELD_TYPES.includes(f.type));
  const set = (p: Partial<FormLimitRule>) => value && onChange({ ...value, ...p });
  return (
    <>
      <ToggleLine checked={!!value} onChange={(v) => onChange(v ? { period: 'YEAR', maxCount: 1, maxAmount: null, amountField: null, perField: null } : null)} label="한도 두기" />
      {value && (
        <div className="form-builder__pair">
          <label className="field"><span className="field__label">기간</span>
            <select className="input" value={value.period} onChange={(e) => set({ period: e.target.value as LimitPeriod })}>
              {(Object.keys(LIMIT_PERIOD_LABEL) as LimitPeriod[]).map((p) => <option key={p} value={p}>{LIMIT_PERIOD_LABEL[p]}</option>)}
            </select>
          </label>
          <label className="field"><span className="field__label">기준 단위</span>
            <select className="input" value={value.perField ?? ''} onChange={(e) => set({ perField: e.target.value || null })}>
              <option value="">사원별</option>
              {per.map((f) => <option key={f.key} value={f.key}>사원 + {f.label}별</option>)}
            </select>
          </label>
          <label className="field"><span className="field__label">횟수 한도(회)</span>
            <input className="input" type="number" step={1} min={1} value={value.maxCount ?? ''} onChange={(e) => set({ maxCount: numOrNull(e.target.value) })} />
          </label>
          <label className="field"><span className="field__label">금액 칸</span>
            <select className="input" value={value.amountField ?? ''} onChange={(e) => set({ amountField: e.target.value || null, maxAmount: e.target.value ? value.maxAmount : null })}>
              <option value="">금액 한도 없음</option>
              {money.map((f) => <option key={f.key} value={f.key}>{f.label}</option>)}
            </select>
          </label>
          {value.amountField && (
            <label className="field"><span className="field__label">금액 한도(원)</span>
              <input className="input" type="number" step={1} min={1} value={value.maxAmount ?? ''} onChange={(e) => set({ maxAmount: numOrNull(e.target.value) })} />
            </label>
          )}
        </div>
      )}
    </>
  );
}

const ITEM_FIELD_TYPES: FieldType[] = ['SELECT', 'TEXT'];
const AMOUNT_FIELD_TYPES: FieldType[] = ['MONEY', 'NUMBER'];
const DIRECTION_LABEL: Record<PayDirection, string> = { PAY: '지급', DEDUCT: '공제' };
const itemLabel = (i: PayItemOption) => `${i.itemName}(${i.itemCode})${i.taxType === 'NONTAX' ? ' · 비과세' : ''}`;
/** 매핑 'value=항목코드' 한 줄씩(선택지가 없는 칸). */
const mapText = (m: Record<string, string> | null) => Object.entries(m ?? {}).map(([k, v]) => `${k}=${v}`).join('\n');
const parseMap = (s: string) => Object.fromEntries(s.split('\n').map((l) => l.split('=').map((x) => x.trim())).filter(([k, v]) => k && v));

/**
 * 급여 연계 설정(#298). 급여항목은 고정 하나 또는 양식 칸 값별 매핑(예: 대상=본인 → 본인 학자금, 자녀 → 자녀 학자금).
 * 금액은 양식 금액 칸·고정 금액·계산식(양식 숫자·금액 칸을 FORM_칸키 변수로), 반영 월은 승인월·다음 달·날짜 칸이 가리키는 달.
 * 사내 운영 설정이고 법정 기준값이 아니다. 서버가 게시 때 항목 존재·지급/공제 구분·비과세 확인 칸을 다시 검사한다.
 */
export function PayrollLinkEditor({ value, onChange, fields, items }: {
  value: PayrollLinkRule | null; onChange: (v: PayrollLinkRule | null) => void; fields: FormField[]; items: PayItemOption[];
}) {
  const set = (p: Partial<PayrollLinkRule>) => value && onChange({ ...value, ...p });
  const kindItems = value?.direction === 'PAY' ? items.filter((i) => i.itemKind === value.direction) : [];
  const mapField = value?.itemField ? fields.find((f) => f.key === value.itemField) : undefined;
  const numberFields = fields.filter((f) => AMOUNT_FIELD_TYPES.includes(f.type));
  const itemSelect = (code: string | null, onPick: (c: string | null) => void, label: string) => (
    <select className="input" aria-label={label} value={code ?? ''} onChange={(e) => onPick(e.target.value || null)}>
      <option value="">고르세요</option>
      {kindItems.map((i) => <option key={i.itemCode} value={i.itemCode}>{itemLabel(i)}</option>)}
    </select>
  );
  return (
    <>
      <label className="check"><input type="checkbox" checked={!!value}
        onChange={(e) => onChange(e.target.checked ? {
          direction: 'PAY', itemCode: null, itemField: null, itemMap: null,
          amountSource: 'FIELD', amountField: fields.find((f) => f.type === 'MONEY')?.key ?? null, fixedAmount: null, formula: null,
          monthRule: 'NEXT_MONTH', monthField: null,
        } : null)} /> 급여 연계 사용</label>
      {value && (
        <div className="form-builder__pair">
          <label className="field"><span className="field__label">지급/공제</span>
            <select className="input" value={value.direction} onChange={(e) => set({ direction: e.target.value as PayDirection, itemCode: null, itemMap: value.itemField ? {} : null })}>
              {(Object.keys(DIRECTION_LABEL) as PayDirection[]).map((d) => <option key={d} value={d} disabled={d === 'DEDUCT'}>{DIRECTION_LABEL[d]}</option>)}
            </select>
          </label>
          <label className="field"><span className="field__label">급여항목 정하는 방법</span>
            <select className="input" value={value.itemField === null ? 'FIXED' : 'MAP'}
              onChange={(e) => set(e.target.value === 'FIXED' ? { itemField: null, itemMap: null } : { itemCode: null, itemField: fields.find((f) => ITEM_FIELD_TYPES.includes(f.type))?.key ?? '', itemMap: {} })}>
              <option value="FIXED">고정 항목 하나</option>
              <option value="MAP">양식 칸 값별로 다른 항목</option>
            </select>
          </label>
          {value.itemField === null ? (
            <label className="field"><span className="field__label">급여항목</span>
              {itemSelect(value.itemCode, (c) => set({ itemCode: c }), '급여항목')}
            </label>
          ) : (
            <>
              <label className="field"><span className="field__label">항목을 가를 칸</span>
                <select className="input" value={value.itemField} onChange={(e) => set({ itemField: e.target.value, itemMap: {} })}>
                  <option value="">고르세요</option>
                  {fields.filter((f) => ITEM_FIELD_TYPES.includes(f.type)).map((f) => <option key={f.key} value={f.key}>{f.label}</option>)}
                </select>
              </label>
              {mapField?.options?.length ? mapField.options.map((o) => (
                <label key={o.value} className="field"><span className="field__label">{o.label} →</span>
                  {itemSelect(value.itemMap?.[o.value] ?? null, (c) => {
                    const next = { ...(value.itemMap ?? {}) };
                    if (c) next[o.value] = c; else delete next[o.value];
                    set({ itemMap: next });
                  }, `${o.label} 급여항목`)}
                </label>
              )) : mapField && (
                <label className="field"><span className="field__label">칸 값=항목 코드(한 줄에 하나)</span>
                  <textarea className="input" rows={3} placeholder={'SELF=SELF_EDU\nCHILD=SCHOOL_AID'} defaultValue={mapText(value.itemMap)}
                    onChange={(e) => set({ itemMap: parseMap(e.target.value) })} />
                </label>
              )}
            </>
          )}
          <label className="field"><span className="field__label">금액 출처</span>
            <select className="input" value={value.amountSource} onChange={(e) => set({ amountSource: e.target.value as AmountSource })}>
              {(Object.keys(AMOUNT_SOURCE_LABEL) as AmountSource[]).map((s) => <option key={s} value={s}>{AMOUNT_SOURCE_LABEL[s]}</option>)}
            </select>
          </label>
          {value.amountSource === 'FIELD' && (
            <label className="field"><span className="field__label">금액 칸</span>
              <select className="input" value={value.amountField ?? ''} onChange={(e) => set({ amountField: e.target.value || null })}>
                <option value="">고르세요</option>
                {numberFields.map((f) => <option key={f.key} value={f.key}>{f.label}</option>)}
              </select>
            </label>
          )}
          {value.amountSource === 'FIXED' && (
            <label className="field"><span className="field__label">고정 금액(원)</span>
              <input className="input" type="number" step={1} min={1} value={value.fixedAmount ?? ''} onChange={(e) => set({ fixedAmount: numOrNull(e.target.value) })} />
            </label>
          )}
          {value.amountSource === 'FORMULA' && (
            <label className="field"><span className="field__label">계산식(원 단위로 끊어요)</span>
              <input className="input" maxLength={500} value={value.formula ?? ''} onChange={(e) => set({ formula: e.target.value })}
                placeholder={numberFields[0] ? `${formVariable(numberFields[0].key)} * 0.5` : '숫자·금액 칸을 먼저 넣어 주세요'} />
              <span className="muted sm">쓸 수 있는 변수: {numberFields.map((f) => formVariable(f.key)).join(', ') || '없음'}</span>
            </label>
          )}
          <label className="field"><span className="field__label">반영 월</span>
            <select className="input" value={value.monthRule} onChange={(e) => set({ monthRule: e.target.value as MonthRule })}>
              {(Object.keys(MONTH_RULE_LABEL) as MonthRule[]).map((m) => <option key={m} value={m}>{MONTH_RULE_LABEL[m]}</option>)}
            </select>
          </label>
          {value.monthRule === 'FIELD' && (
            <label className="field"><span className="field__label">날짜 칸(조건 없는 필수 칸)</span>
              <select className="input" value={value.monthField ?? ''} onChange={(e) => set({ monthField: e.target.value || null })}>
                <option value="">고르세요</option>
                {fields.filter((f) => f.type === 'DATE' && f.required && !f.showIf?.length && !f.requiredIf?.length)
                  .map((f) => <option key={f.key} value={f.key}>{f.label}</option>)}
              </select>
            </label>
          )}
        </div>
      )}
    </>
  );
}

/**
 * 이 양식의 신청서와 승인 후 취소(#298). 반영 월 급여가 마감 전이면 원장 줄을 취소하고, 마감 후면 다음 열린 급여 월에
 * 반대 금액 정산 줄을 넣는다(서버가 판단).
 */
function LinkedRequests({ api, formId, canWrite }: { api: FormApi; formId: number; canWrite: boolean }) {
  const [rows, setRows] = useState<ManagedRequest[] | null>(null);
  const [reload, setReload] = useState(0);
  const [target, setTarget] = useState<number | null>(null);
  const [reason, setReason] = useState('');
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    api.requests(formId).then((l) => { if (alive) setRows(l); }, (e: unknown) => { if (alive) { setRows([]); setMsg({ ok: false, text: errorOf(e, '신청서를 불러오지 못했어요') }); } });
    return () => { alive = false; };
  }, [api, formId, reload]);
  const cancel = async () => {
    if (target === null) return;
    setBusy(true); setMsg(null);
    try {
      await api.cancelRequest(formId, target, reason.trim());
      setMsg({ ok: true, text: '승인을 취소했어요. 급여 입력 원장 줄을 취소하거나 마감된 달이면 다음 급여에 정산 줄을 넣었어요' });
      setTarget(null); setReason(''); setReload((n) => n + 1);
    } catch (e) { setMsg({ ok: false, text: errorOf(e, '취소하지 못했어요') }); } finally { setBusy(false); }
  };
  return (
    <Card i={7} className="emp-list">
      <CardHead title="신청서 · 승인 후 취소" sub="승인 건을 취소하면 연계된 내역도 함께 취소·정산돼요"
        right={<button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="신청서 새로 고침"><LuRefreshCw /></button>} />
      {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
      {target !== null && canWrite && (
        <div className="toolbar">
          <label className="field"><span className="field__label">취소 사유(신청서 {target})</span>
            <input className="input" maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} />
          </label>
          <Actions primary={<button type="button" className="glass pill" disabled={busy || !reason.trim()} onClick={() => void cancel()}>취소 확정</button>}>
            <button type="button" className="btn btn--ghost" onClick={() => setTarget(null)}>닫기</button>
          </Actions>
        </div>
      )}
      {rows === null ? <p className="muted">불러오는 중…</p> : rows.length === 0 ? <p className="muted">신청서가 없어요</p> : (
        <div className="table-wrap">
          <table className="emp-table table--cards">
            <thead><tr><th>제목</th><th>사원</th><th>상신</th><th>상태</th><th aria-label="동작" /></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.requestId}>
                  <td className="table__main"><strong>{r.title}</strong>{r.cancelReason && <span className="muted sm"> · 취소 사유: {r.cancelReason}</span>}</td>
                  <td className="num" data-label="사원">{r.empId}</td>
                  <td className="num" data-label="상신">{shortDateTime(r.submittedAt)}</td>
                  <td><Badge tone={STATUS_TONE[r.status]}>{FORM_STATUS_LABEL[r.status]}</Badge></td>
                  <td>{canWrite && r.status === 'APPROVED' && <button type="button" className="btn btn--ghost" onClick={() => { setTarget(r.requestId); setReason(''); }}>승인 후 취소</button>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

function FieldProps({ field, before, onChange }: { field: FormField; before: FormField[]; onChange: (p: Partial<FormField>) => void }) {
  const [opts, setOpts] = useState(optionsText(field));
  useEffect(() => setOpts(optionsText(field)), [field.key]); // eslint-disable-line react-hooks/exhaustive-deps -- 다른 칸을 고를 때만 다시 채운다
  return (
    <section className="form-builder__props" aria-label="칸 설정">
      <h4 className="subhead">칸 설정 — {FIELD_TYPE_LABEL[field.type]}</h4>
      <label className="field"><span className="field__label">칸 이름</span>
        <input className="input" maxLength={100} value={field.label} onChange={(e) => onChange({ label: e.target.value })} />
      </label>
      <label className="field"><span className="field__label">칸 키(영문, 양식 안에서 하나)</span>
        <input className="input" maxLength={30} value={field.key} onChange={(e) => onChange({ key: e.target.value })} />
      </label>
      <ToggleLine checked={field.required} onChange={(v) => onChange({ required: v })} label="필수">{field.type === 'APPROVER_CHECK' ? '필수(체크하지 않으면 최종 승인 불가)' : '필수'}</ToggleLine>
      {field.type === 'APPROVER_CHECK' && <p className="muted sm">신청자에게는 보이지 않고, 결재 차례인 결재자만 체크해요. 누가 언제 체크했는지 신청서에 남아요.</p>}
      {(field.type === 'NUMBER' || field.type === 'MONEY') && (
        <div className="form-builder__pair">
          <label className="field"><span className="field__label">최소</span><input className="input" type="number" step={1} value={field.min ?? ''} onChange={(e) => onChange({ min: numOrNull(e.target.value) })} /></label>
          <label className="field"><span className="field__label">최대</span><input className="input" type="number" step={1} value={field.max ?? ''} onChange={(e) => onChange({ max: numOrNull(e.target.value) })} /></label>
        </div>
      )}
      {(field.type === 'TEXT' || field.type === 'TEXTAREA') && (
        <label className="field"><span className="field__label">최대 글자 수</span>
          <input className="input" type="number" step={1} min={1} value={field.maxLength ?? ''} onChange={(e) => onChange({ maxLength: numOrNull(e.target.value) })} />
        </label>
      )}
      {field.type === 'SELECT' && (
        <>
          <label className="field"><span className="field__label">선택지(한 줄에 하나, 값=이름)</span>
            <textarea className="input" rows={4} value={opts} onChange={(e) => { setOpts(e.target.value); const o = parseOptions(e.target.value); onChange({ options: o.length ? o : null, codeGroup: o.length ? null : field.codeGroup }); }} />
          </label>
          <label className="field"><span className="field__label">또는 공통코드 그룹(선택지가 비었을 때)</span>
            <input className="input" value={field.codeGroup ?? ''} disabled={!!field.options?.length} onChange={(e) => onChange({ codeGroup: e.target.value.trim() || null })} />
          </label>
        </>
      )}
      {field.type !== 'APPROVER_CHECK' && (
        <>
          <ConditionInput title="이 조건일 때만 보이기" value={field.showIf} before={before} onChange={(c) => onChange({ showIf: c })} />
          <ConditionInput title="이 조건일 때 필수" value={field.requiredIf} before={before} onChange={(c) => onChange({ requiredIf: c })} />
        </>
      )}
    </section>
  );
}

/** 조건 하나(앞쪽 칸 값 IN). 설계 4.2 는 AND 목록이지만 화면은 1차로 조건 하나만 만든다. 서버에 있는 여러 조건은 그대로 둔다. */
function ConditionInput({ title, value, before, onChange }: {
  title: string; value: FormCondition[] | null; before: FormField[]; onChange: (c: FormCondition[] | null) => void;
}) {
  const id = useId();
  const c = value?.[0];
  const source = before.find((f) => f.key === c?.field);
  const choices = source?.type === 'CHECKBOX' ? [{ value: 'true', label: '예' }, { value: 'false', label: '아니요' }] : source?.options ?? [];
  return (
    <fieldset className="field">
      <legend className="field__label">{title}</legend>
      <select id={id} className="input" aria-label={`${title} 기준 칸`} value={c?.field ?? ''} disabled={(value?.length ?? 0) > 1}
        onChange={(e) => onChange(e.target.value ? [{ field: e.target.value, op: 'IN', values: [] }] : null)}>
        <option value="">조건 없음</option>
        {before.filter((f) => f.type === 'SELECT' || f.type === 'CHECKBOX').map((f) => <option key={f.key} value={f.key}>{f.label}</option>)}
      </select>
      {c && (value?.length ?? 0) === 1 && (choices.length ? choices.map((o) => (
        <label key={o.value} className="check"><input type="checkbox" checked={c.values.includes(o.value)}
          onChange={(e) => onChange([{ ...c, values: e.target.checked ? [...c.values, o.value] : c.values.filter((v) => v !== o.value) }])} /> {o.label}</label>
      )) : (
        <input className="input" aria-label={`${title} 값(쉼표로 구분)`} value={c.values.join(',')}
          onChange={(e) => onChange([{ ...c, values: e.target.value.split(',').map((s) => s.trim()).filter(Boolean) }])} />
      ))}
      {(value?.length ?? 0) > 1 && <p className="muted">조건 {value!.length}개(모두 만족) — 화면에서는 고칠 수 없어요</p>}
    </fieldset>
  );
}

