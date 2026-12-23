import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuListChecks, LuPencil, LuPlus, LuRefreshCw, LuShieldAlert, LuTrash2 } from 'react-icons/lu';
import { attendanceCodeApi, type AttendanceCode, type AttendanceCodeApi } from '../api/attendanceCodes';
import type { CodeApi } from '../api/codes';
import {
  cycleLabel, GRANT_CYCLES, leaveGrantApi, mmddText, targetText, validateRule, validityText, VALIDITY_TYPES,
  type GrantCycle, type LeaveGrantApi, type LeaveGrantRule, type LeaveGrantRuleInput, type ValidityType,
} from '../api/leaveGrants';
import type { OrgApi } from '../api/org';
import { seoulToday } from '../lib/orgTree';
import { EMPTY_TARGET_RULE, type TargetRule, type TargetRuleApi } from '../api/targetRules';
import { ApiError } from '../api/types';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import { Badge, Card, CardHead, Modal, PageHead, Toggle, cx } from '../components/ui';
import { Actions } from '../components/ui/Actions';
import { canScreen } from '../nav';
import { useData, useStore } from '../state/store';
import { CodeUsageModal } from './CodesPage';
import { LeaveLedgerTab } from './LeaveLedgerTab';
import { AnnualLeaveTab } from './AnnualLeaveTab';
import { annualLeaveLedgerApi, type AnnualLeaveLedgerApi } from '../api/annualLeaveLedger';

/** 메뉴·API 권한(서버 LeaveGrantController 와 같은 LEAVE_GRANT_MANAGE). 메뉴 표시용이며 실제 차단은 서버가 한다. */
export const canManageLeaveGrants = (permissions: readonly string[]) => permissions.includes('LEAVE_GRANT_MANAGE');

/**
 * 근태관리 > 휴가 부여 관리(#343). 탭 화면: [발생 규칙], [직원별 부여·잔여](#344, 수동 부여·조정·CSV 일괄 부여 #345), [연차](반영 결과·연차 원장·한 사원 다시 반영 #347).
 * 서버: LeaveGrantController(#160). 규칙은 회사 약정휴가·무급휴가에만 쓰고, 법정 연차는 근로기준법 제60조 계산으로 따로 발생한다.
 */
export function LeaveGrantsPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManageLeaveGrants(me.permissions) || !canScreen(me.screens, 'leaveGrants', 'VIEW')) {
    return (
      <>
        <PageHead title="휴가 부여 관리" />
        <Card i={1}>
          <CardHead title="휴가 부여 담당자만 볼 수 있어요" sub="휴가 발생 규칙·부여 관리 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return (
    <LeaveGrantManager api={leaveGrantApi} codeApi={attendanceCodeApi} toast={toast}
      canWrite={canScreen(me.screens, 'leaveGrants', 'WRITE')} canDelete={canScreen(me.screens, 'leaveGrants', 'DELETE')} />
  );
}

type Tab = 'rules' | 'ledger' | 'annual';
const TABS: { id: Tab; label: string }[] = [
  { id: 'rules', label: '발생 규칙' }, { id: 'ledger', label: '직원별 부여·잔여' }, { id: 'annual', label: '연차' },
];

/** 화면 본문. 스토어 없이 api·toast 만 받아서 테스트할 수 있다. canWrite·canDelete = leaveGrants 화면 저장·삭제 권한. */
export function LeaveGrantManager(props: {
  api: LeaveGrantApi; codeApi: Pick<AttendanceCodeApi, 'list'>; toast: (text: string) => void;
  canWrite?: boolean; canDelete?: boolean; today?: string;
  targetApi?: TargetRuleApi; orgApi?: OrgApi; commonCodeApi?: CodeApi; annualApi?: AnnualLeaveLedgerApi;
}) {
  const [tab, setTab] = useState<Tab>('rules');
  return (
    <>
      <PageHead title="휴가 부여 관리" sub="회사가 정한 휴가(리프레시·여름휴가 등)를 언제, 누구에게, 며칠 줄지 정해요" />
      <div className="emp-tabs" role="tablist" aria-label="휴가 부여 관리">
        {TABS.map((t) => (
          <button key={t.id} role="tab" aria-selected={t.id === tab} className={cx(t.id === tab && 'on')} onClick={() => setTab(t.id)}>{t.label}</button>
        ))}
      </div>
      {tab === 'rules' && <GrantRulesTab {...props} />}
      {tab === 'ledger' && <LeaveLedgerTab api={props.api} codeApi={props.codeApi} toast={props.toast} orgApi={props.orgApi} today={props.today}
        canWrite={props.canWrite} />}
      {tab === 'annual' && <AnnualLeaveTab api={props.annualApi ?? annualLeaveLedgerApi} toast={props.toast} canWrite={props.canWrite} />}
    </>
  );
}

interface StepDraft { months: string; days: string }
interface Draft {
  leaveTypeCode: string; ruleName: string; grantCycle: GrantCycle; periodStart: string; periodEnd: string;
  validityType: ValidityType; validityMonths: string; target: TargetRule; carryOver: boolean; carryOverLimitDays: string;
  validFrom: string; validTo: string; active: boolean; steps: StepDraft[];
}
type Editing = { mode: 'create' } | { mode: 'edit'; rule: LeaveGrantRule };

const RULE_PROCESS_TYPES = ['COMPANY', 'UNPAID'];
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const digits = (s: string) => s.replace(/[^0-9]/g, '');
const decimalOnly = (s: string) => s.replace(/[^0-9.]/g, '');
const numOrNull = (s: string) => (s.trim() === '' ? null : Number(s));
const isEmptyTarget = (t: TargetRule) => t.groups.length === 0 && t.include.length === 0 && t.exclude.length === 0;

const emptyDraft = (today: string, leaveTypeCode: string): Draft => ({
  leaveTypeCode, ruleName: '', grantCycle: 'HIRE_ANNIVERSARY', periodStart: '', periodEnd: '', validityType: 'MONTHS',
  validityMonths: '12', target: { ...EMPTY_TARGET_RULE }, carryOver: false, carryOverLimitDays: '', validFrom: today, validTo: '',
  active: true, steps: [{ months: '0', days: '' }],
});
const draftOf = (r: LeaveGrantRule): Draft => ({
  leaveTypeCode: r.leaveTypeCode, ruleName: r.ruleName, grantCycle: r.grantCycle, periodStart: r.periodStart ?? '', periodEnd: r.periodEnd ?? '',
  validityType: r.validityType, validityMonths: r.validityMonths == null ? '' : String(r.validityMonths),
  target: r.target ?? { ...EMPTY_TARGET_RULE }, carryOver: r.carryOver,
  carryOverLimitDays: r.carryOverLimitDays == null ? '' : String(r.carryOverLimitDays), validFrom: r.validFrom, validTo: r.validTo ?? '',
  active: r.active, steps: r.steps.map((s) => ({ months: String(s.minServiceMonths), days: String(s.days) })),
});
/** 화면 입력 → 서버 RuleRequest. 주기·유효기간에 안 쓰는 칸은 null 로 보낸다(서버가 넣으면 400). 대상 비우면 null = 모든 재직 사원. */
const inputOf = (d: Draft): LeaveGrantRuleInput => ({
  leaveTypeCode: d.leaveTypeCode, ruleName: d.ruleName, grantCycle: d.grantCycle,
  periodStart: d.grantCycle === 'PERIOD' ? d.periodStart : null, periodEnd: d.grantCycle === 'PERIOD' ? d.periodEnd : null,
  validityType: d.validityType, validityMonths: d.validityType === 'MONTHS' ? numOrNull(d.validityMonths) : null,
  target: isEmptyTarget(d.target) ? null : d.target, carryOver: d.carryOver,
  carryOverLimitDays: d.carryOver ? numOrNull(d.carryOverLimitDays) : null,
  validFrom: d.validFrom.trim() || null, validTo: d.validTo.trim() || null, active: d.active,
  steps: d.steps.map((s) => ({ minServiceMonths: s.months.trim() === '' ? NaN : Number(s.months), days: s.days.trim() === '' ? NaN : Number(s.days) })),
});
const stepsText = (r: LeaveGrantRule) => r.steps.map((s) => `${s.minServiceMonths}개월↑ ${s.days}일`).join(' · ');
const cycleText = (r: LeaveGrantRule) => (r.grantCycle === 'PERIOD'
  ? `${cycleLabel(r.grantCycle)} (${mmddText(r.periodStart)} ~ ${mmddText(r.periodEnd)})` : cycleLabel(r.grantCycle));

const IN_USE_GUIDE = '원장에 쓰인 규칙이라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요';

function GrantRulesTab({ api, codeApi, toast, canWrite = true, canDelete = true, today = seoulToday(), targetApi, orgApi, commonCodeApi }: {
  api: LeaveGrantApi; codeApi: Pick<AttendanceCodeApi, 'list'>; toast: (text: string) => void;
  canWrite?: boolean; canDelete?: boolean; today?: string; targetApi?: TargetRuleApi; orgApi?: OrgApi; commonCodeApi?: CodeApi;
}) {
  const [rules, setRules] = useState<LeaveGrantRule[] | null>(null);
  const [codes, setCodes] = useState<AttendanceCode[]>([]);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [draft, setDraft] = useState<Draft>(emptyDraft(today, ''));
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [deleting, setDeleting] = useState<LeaveGrantRule | null>(null);
  const [deleteError, setDeleteError] = useState<{ text: string; inUse: boolean } | null>(null);
  const [usageRule, setUsageRule] = useState<LeaveGrantRule | null>(null);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);
  const closeUsage = useCallback(() => setUsageRule(null), []);
  const close = useCallback(() => setEditing(null), []);

  useEffect(() => {
    let alive = true;
    api.rules().then((r) => { if (alive) setRules(r); }, fail);
    return () => { alive = false; };
  }, [api, reload, fail]);
  useEffect(() => {
    let alive = true;
    codeApi.list('LEAVE_TYPE').then((c) => { if (alive) setCodes(c); }, fail);
    return () => { alive = false; };
  }, [codeApi, fail]);

  /** 규칙을 붙일 수 있는 휴가 종류: 회사 약정휴가·무급휴가 중 사용 중인 것(서버 requireRuleCode). */
  const choices = useMemo(() => codes.filter((c) => RULE_PROCESS_TYPES.includes(c.processType) && c.active), [codes]);
  const codeName = (code: string) => codes.find((c) => c.code === code)?.name ?? code;
  /** 사용처 모달은 공통코드 사용처와 같은 모양이라 공통 부품을 쓰고, 규칙 ID 를 코드 자리에 넣는다. */
  const usageApi = useMemo(() => ({
    usages: (_g: string, code: string) => api.usages(Number(code)),
    usageRows: (_g: string, code: string, table: string, page: number) => api.usageRows(Number(code), table, page),
  }), [api]);
  const usageTarget = useMemo(() => (usageRule
    ? { groupCode: 'LEAVE_GRANT_RULE', code: String(usageRule.ruleId), name: usageRule.ruleName } : null), [usageRule]);

  const openCreate = () => { setDraft(emptyDraft(today, choices[0]?.code ?? '')); setFormError(null); setEditing({ mode: 'create' }); };
  const openEdit = (r: LeaveGrantRule) => { setDraft(draftOf(r)); setFormError(null); setEditing({ mode: 'edit', rule: r }); };
  const set = (patch: Partial<Draft>) => setDraft((d) => ({ ...d, ...patch }));
  const setStep = (i: number, patch: Partial<StepDraft>) => setDraft((d) => ({ ...d, steps: d.steps.map((s, j) => (j === i ? { ...s, ...patch } : s)) }));
  const pickCycle = (c: GrantCycle) => set({ grantCycle: c, ...(c !== 'PERIOD' && draft.validityType === 'PERIOD_END' ? { validityType: 'MONTHS' as const } : {}) });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!editing) return;
    const input = inputOf(draft);
    const err = validateRule(input);
    if (err) { setFormError(err); return; }
    setSaving(true);
    try {
      if (editing.mode === 'create') {
        await api.create(input);
        toast(`발생 규칙 '${input.ruleName.trim()}'을 추가했어요`);
      } else {
        await api.update(editing.rule.ruleId, input);
        toast(`발생 규칙 '${input.ruleName.trim()}'을 수정했어요`);
      }
      setEditing(null);
      setReload((n) => n + 1);
    } catch (e2) {
      setFormError(errText(e2, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  const confirmDelete = async () => {
    if (!deleting) return;
    setSaving(true);
    try {
      await api.remove(deleting.ruleId);
      toast(`발생 규칙 '${deleting.ruleName}'을 삭제했어요`);
      setDeleting(null);
      setReload((n) => n + 1);
    } catch (e) {
      if (e instanceof ApiError && e.status === 409) setDeleteError({ text: `${IN_USE_GUIDE}. ${e.message}`, inUse: true });
      else setDeleteError({ text: errText(e, '삭제하지 못했어요'), inUse: false });
    } finally {
      setSaving(false);
    }
  };

  const showUsageOf = (r: LeaveGrantRule) => { setDeleting(null); setUsageRule(r); };

  return (
    <>
      <Card i={1}>
        <CardHead
          title="발생 규칙"
          sub="법정 연차는 이 규칙으로 만들지 않아요. 근로기준법 제60조 계산으로 자동 발생해요"
          right={(
            <Actions label="발생 규칙 동작" primary={canWrite && (
              <button className="btn btn--primary" onClick={openCreate} disabled={rules === null}><LuPlus /> 규칙 추가</button>
            )}>
              <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
            </Actions>
          )}
        />
        {rules === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : rules.length === 0 ? (
          <p className="muted code-empty">등록된 발생 규칙이 없어요</p>
        ) : (
          <div className="table-wrap">
            <table className="code-table table--cards">
              <thead>
                <tr><th>규칙 이름</th><th>휴가 종류</th><th>발생 주기</th><th>유효기간</th><th>대상</th><th>사용 여부</th><th>적용 기간</th><th /></tr>
              </thead>
              <tbody>
                {rules.map((r) => (
                  <tr key={r.ruleId} className={cx(!r.active && 'off')}>
                    <td className="table__main">{r.ruleName}<br /><span className="muted sm">{stepsText(r)}</span></td>
                    <td data-label="휴가 종류">{codeName(r.leaveTypeCode)}</td>
                    <td data-label="발생 주기">{cycleText(r)}</td>
                    <td data-label="유효기간">{validityText(r)}{r.carryOver && <span className="muted sm"> · 이월 {r.carryOverLimitDays}일까지</span>}</td>
                    <td data-label="대상">{targetText(r.target)}</td>
                    <td data-label="사용 여부">{r.active ? <Badge tone="green">사용</Badge> : <Badge tone="amber">사용 안 함</Badge>}</td>
                    <td data-label="적용 기간" className="num">{r.validFrom} ~ {r.validTo ?? '계속'}</td>
                    <td className="code-table__actions btn-row">
                      <button className="btn btn--ghost icon-only" onClick={() => setUsageRule(r)} aria-label={`${r.ruleName} 사용처`}><LuListChecks /></button>
                      {canWrite && <button className="btn btn--ghost icon-only" onClick={() => openEdit(r)} aria-label={`${r.ruleName} 수정`}><LuPencil /></button>}
                      {canDelete && (
                        <button className="btn btn--ghost icon-only" onClick={() => { setDeleteError(null); setDeleting(r); }} aria-label={`${r.ruleName} 삭제`}><LuTrash2 /></button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      <Modal open={editing !== null} onClose={close} title={editing?.mode === 'edit' ? '발생 규칙 수정' : '발생 규칙 추가'}>
        <form className="form" onSubmit={submit} noValidate>
          <label className="field">
            <span className="field__label">규칙 이름</span>
            <input className="input" aria-label="규칙 이름" value={draft.ruleName} maxLength={100} placeholder="예: 근속 리프레시 휴가"
              onChange={(e) => set({ ruleName: e.target.value })} />
          </label>
          <label className="field">
            <span className="field__label">휴가 종류{editing?.mode === 'edit' ? ' (수정할 때는 바꿀 수 없어요)' : ' (근태코드의 회사 약정휴가·무급휴가)'}</span>
            <select className="input" aria-label="휴가 종류" value={draft.leaveTypeCode} disabled={editing?.mode === 'edit'}
              onChange={(e) => set({ leaveTypeCode: e.target.value })}>
              {editing?.mode === 'edit'
                ? <option value={draft.leaveTypeCode}>{codeName(draft.leaveTypeCode)}</option>
                : <>
                    <option value="">골라 주세요</option>
                    {choices.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
                  </>}
            </select>
          </label>

          <div className="form__row">
            <label className="field">
              <span className="field__label">발생 주기</span>
              <select className="input" aria-label="발생 주기" value={draft.grantCycle} onChange={(e) => pickCycle(e.target.value as GrantCycle)}>
                {GRANT_CYCLES.map((c) => <option key={c.value} value={c.value}>{c.label}</option>)}
              </select>
              <span className="muted sm">{GRANT_CYCLES.find((c) => c.value === draft.grantCycle)?.hint}</span>
            </label>
            <label className="field">
              <span className="field__label">유효기간</span>
              <select className="input" aria-label="유효기간" value={draft.validityType} onChange={(e) => set({ validityType: e.target.value as ValidityType })}>
                {VALIDITY_TYPES.filter((v) => v.value !== 'PERIOD_END' || draft.grantCycle === 'PERIOD')
                  .map((v) => <option key={v.value} value={v.value}>{v.label}</option>)}
              </select>
            </label>
          </div>
          {(draft.grantCycle === 'PERIOD' || draft.validityType === 'MONTHS') && (
            <div className="form__row">
              {draft.grantCycle === 'PERIOD' && (
                <>
                  <label className="field">
                    <span className="field__label">기간 시작 (MMDD)</span>
                    <input className="input" inputMode="numeric" aria-label="기간 시작" maxLength={4} placeholder="0701" value={draft.periodStart}
                      onChange={(e) => set({ periodStart: digits(e.target.value) })} />
                  </label>
                  <label className="field">
                    <span className="field__label">기간 끝 (MMDD)</span>
                    <input className="input" inputMode="numeric" aria-label="기간 끝" maxLength={4} placeholder="0831" value={draft.periodEnd}
                      onChange={(e) => set({ periodEnd: digits(e.target.value) })} />
                  </label>
                </>
              )}
              {draft.validityType === 'MONTHS' && (
                <label className="field">
                  <span className="field__label">유효 개월 수 (1~120)</span>
                  <input className="input" inputMode="numeric" aria-label="유효 개월 수" value={draft.validityMonths}
                    onChange={(e) => set({ validityMonths: digits(e.target.value) })} />
                </label>
              )}
            </div>
          )}

          <fieldset className="field">
            <legend className="field__label">근속 단계 (근속월수가 이 값 이상인 가장 큰 구간의 일수를 줘요, 0.5일 단위)</legend>
            <div className="table-wrap">
              <table className="code-table table--fill" aria-label="근속 단계">
                <thead><tr><th>최소 근속월수</th><th>일수</th><th /></tr></thead>
                <tbody>
                  {draft.steps.map((s, i) => (
                    <tr key={i}>
                      <td><input className="input" inputMode="numeric" aria-label={`${i + 1}번째 구간 최소 근속월수`} value={s.months}
                        onChange={(e) => setStep(i, { months: digits(e.target.value) })} /></td>
                      <td><input className="input" inputMode="decimal" aria-label={`${i + 1}번째 구간 일수`} value={s.days}
                        onChange={(e) => setStep(i, { days: decimalOnly(e.target.value) })} /></td>
                      <td className="code-table__actions">
                        <button type="button" className="btn btn--ghost icon-only" aria-label={`${i + 1}번째 구간 삭제`} disabled={draft.steps.length <= 1}
                          onClick={() => setDraft((d) => ({ ...d, steps: d.steps.filter((_, j) => j !== i) }))}><LuTrash2 /></button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <Actions>
              <button type="button" className="btn btn--ghost" disabled={draft.steps.length >= 50}
                onClick={() => setDraft((d) => ({ ...d, steps: [...d.steps, { months: '', days: '' }] }))}><LuPlus /> 구간 추가</button>
            </Actions>
          </fieldset>

          <div className="field">
            <span className="field__label">대상 (비우면 모든 재직 사원)</span>
            <TargetRuleEditor value={draft.target} onChange={(t) => set({ target: t })} date={draft.validFrom || today}
              api={targetApi} orgApi={orgApi} codeApi={commonCodeApi} />
          </div>

          <div className="form__row">
            <div className="field">
              <span className="field__label">이월</span>
              <Toggle checked={draft.carryOver} onChange={(v) => set({ carryOver: v, carryOverLimitDays: v ? draft.carryOverLimitDays : '' })} label="이월" />
            </div>
            {draft.carryOver && (
              <label className="field">
                <span className="field__label">이월 한도 일수</span>
                <input className="input" inputMode="decimal" aria-label="이월 한도 일수" value={draft.carryOverLimitDays}
                  onChange={(e) => set({ carryOverLimitDays: decimalOnly(e.target.value) })} />
              </label>
            )}
          </div>
          <div className="form__row">
            <label className="field">
              <span className="field__label">적용 시작일 (YYYY-MM-DD)</span>
              <input className="input" type="date" aria-label="적용 시작일" value={draft.validFrom} onChange={(e) => set({ validFrom: e.target.value })} />
            </label>
            <label className="field">
              <span className="field__label">적용 종료일 (비우면 계속)</span>
              <input className="input" type="date" aria-label="적용 종료일" value={draft.validTo} onChange={(e) => set({ validTo: e.target.value })} />
            </label>
            <div className="field">
              <span className="field__label">사용 여부</span>
              <Toggle checked={draft.active} onChange={(v) => set({ active: v })} label="사용 여부" />
            </div>
          </div>
          {formError && <p className="badge badge--red" role="alert">{formError}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={close}>취소</button>
            <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
          </div>
        </form>
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="발생 규칙 삭제">
        <div className="form">
          <p>{deleting && `발생 규칙 '${deleting.ruleName}'을 삭제할까요? 되돌릴 수 없어요.`}</p>
          {deleteError && <p className="badge badge--red" role="alert">{deleteError.text}</p>}
          <div className="form__actions">
            {deleteError?.inUse && deleting && (
              <button type="button" className="btn btn--ghost" onClick={() => showUsageOf(deleting)}>사용처 보기</button>
            )}
            <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>취소</button>
            <button type="button" className="btn btn--primary" onClick={() => void confirmDelete()} disabled={saving || !!deleteError?.inUse}>
              {saving ? '삭제 중…' : '삭제'}
            </button>
          </div>
        </div>
      </Modal>

      <CodeUsageModal api={usageApi} target={usageTarget} onClose={closeUsage} onError={fail} />
    </>
  );
}
