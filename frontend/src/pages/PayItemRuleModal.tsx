import { useEffect, useState } from 'react';
import type { ItemRule, PayItem, PayItemApi, RuleEntry } from '../api/payItems';
import { EMPTY_TARGET_RULE, validateTargetRule } from '../api/targetRules';
import { monthEnd } from '../api/payRuns';
import { employeeSearchApi } from '../api/employeeSearch';
import { EmployeePicker } from '../components/EmployeePicker';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import { Actions, DateField, Modal, MoneyInput, Segmented, won } from '../components/ui';

const labels = { INCLUDE: '포함 조건', EXCLUDE: '제외 조건', OMIT: '사원 제외', AMOUNT: '사원 금액 지정' };
const tabs = ['이력', '대상 조건', '사원 예외'] as const;
const message = (e: unknown) => e instanceof Error ? e.message : '조건·예외를 처리하지 못했어요';

export function PayItemRuleModal({ item, api, canWrite, canDelete, close }: {
  item: PayItem; api: PayItemApi; canWrite: boolean; canDelete: boolean; close: () => void;
}) {
  const [tab, setTab] = useState<typeof tabs[number]>('이력');
  const [entries, setEntries] = useState<RuleEntry[]>([]);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState('');
  const [confirm, setConfirm] = useState<number | null>(null);
  const [revision, setRevision] = useState(0);
  const blank: ItemRule = { kind: 'INCLUDE', start: item.effectiveFrom, end: item.effectiveTo ?? '',
    target: EMPTY_TARGET_RULE, empId: null, amount: null, reason: '' };
  const [form, setForm] = useState(blank);
  const set = (change: Partial<ItemRule>) => setForm((prev) => ({ ...prev, ...change }));
  const options = item.ordinaryWage ? tabs.filter((t) => t !== '사원 예외') : tabs;
  const personal = tab === '사원 예외';
  useEffect(() => {
    let alive = true;
    api.history(item.payItemId).then((rows) => { if (alive) setEntries(rows); })
      .catch((e) => { if (alive) setError(message(e)); }).finally(() => { if (alive) setBusy(false); });
    return () => { alive = false; };
  }, [api, item.payItemId, revision]);

  async function change(id?: number) {
    setError('');
    if (!id) {
      if (!form.start || !form.end || form.start > form.end || form.start < item.effectiveFrom ||
          (item.effectiveTo && form.end > item.effectiveTo) || !form.reason.trim()) {
        return setError('항목 기간 안에서 시작일·종료일과 사유를 입력해 주세요');
      }
      if (personal && !form.empId) return setError('사원을 선택해 주세요');
      if (form.kind === 'AMOUNT' && (!form.amount || !Number.isSafeInteger(form.amount) || form.amount < 0)) {
        return setError('지정 금액을 양의 원 단위 정수로 입력해 주세요');
      }
      const invalid = form.target && validateTargetRule(form.target);
      if (invalid) return setError(invalid);
    }
    setBusy(true);
    try {
      if (id) await api.revokeRule(item.payItemId, id);
      else await api.addRule(item.payItemId, form);
      setConfirm(null);
      setTab('이력');
      setEntries([]);
      setRevision((r) => r + 1);
    } catch (e) { setError(message(e)); setBusy(false); }
  }

  return <Modal open title={item.itemName + ' · 조건·예외'} onClose={close}>
    <div className="section-stack">
      <p className="muted sm">항목 기간 {item.effectiveFrom} ~ {item.effectiveTo ?? '계속'} · 귀속월 말일 기준</p>
      {item.ordinaryWage && <p>최저임금 점검 항목은 사원 예외를 등록할 수 없어요.</p>}
      {item.premiumKind ? <p>법정수당에는 조건·예외를 등록할 수 없어요.</p> :
        canWrite && <Segmented small label="조건·예외 관리" options={options} value={tab} onChange={(next) => {
          if (busy || tab === next) return;
          setTab(next); setError(''); setConfirm(null);
          setForm(next === '사원 예외' ? { ...blank, target: null, kind: 'OMIT' } : blank);
        }} />}
      {error && <p role="alert" className="badge badge--red">{error}</p>}
      {tab === '이력' ? <>
        {busy ? <p>불러오는 중…</p> : !entries.length && !error && <p>등록된 조건·예외가 없어요.</p>}
        {[...entries].reverse().map((e) => <div className="section-stack" key={e.id}>
          <strong>#{e.id} {labels[e.rule.kind]} {e.employee} {e.rule.amount != null && won(e.rule.amount)}</strong>
          <p style={{ overflowWrap: 'anywhere' }}>{e.rule.start} ~ {e.rule.end} · {e.rule.reason}</p>
          {e.rule.target && <details><summary>조건 보기</summary>
            <TargetRuleEditor groupsOnly disabled date={monthEnd(e.rule.start.slice(0, 7))} value={e.rule.target} onChange={() => {}} />
          </details>}
          <p className="muted sm">등록 {e.createdAt.slice(0, 16).replace('T', ' ')} · {e.createdBy}
            {e.revokedAt && <> / 취소 {e.revokedAt.slice(0, 16).replace('T', ' ')} · {e.revokedBy}</>}</p>
          {!e.revokedAt && canDelete && <Actions primary={<button className="glass pill" disabled={busy}
            onClick={() => confirm === e.id ? void change(e.id) : setConfirm(e.id)}>
            {confirm === e.id ? '등록 취소 확정' : '등록 취소'}</button>} />}
        </div>)}
      </> : <div className="form form--grid">
        <label className="field"><span className="field__label">적용 방식</span>
          <select className="input" value={form.kind} onChange={(e) => set({ kind: e.target.value as ItemRule['kind'], amount: null })}>
            {(personal ? ['OMIT', 'AMOUNT'] as const : ['INCLUDE', 'EXCLUDE'] as const)
              .map((k) => <option key={k} value={k}>{labels[k]}</option>)}
          </select></label>
        {personal && <EmployeePicker multiple={false} label="사원" includeRetired api={employeeSearchApi}
          value={form.empId ? [form.empId] : []} onChange={(ids) => set({ empId: ids[0] ?? null })} />}
        {form.kind === 'AMOUNT' && <label className="field"><span className="field__label">지정 금액(원)</span>
          <MoneyInput value={form.amount} onChange={(v) => set({ amount: v ? Number(v) : null })} /></label>}
        <label className="field"><span className="field__label">시작일</span>
          <DateField required value={form.start} min={item.effectiveFrom} onChange={(start) => set({ start })} /></label>
        <label className="field"><span className="field__label">종료일</span>
          <DateField required value={form.end} min={form.start} onChange={(end) => set({ end })} /></label>
        <label className="field field--wide"><span className="field__label">사유</span>
          <input className="input" required maxLength={200} value={form.reason} onChange={(e) => set({ reason: e.target.value })} /></label>
        {form.target && <TargetRuleEditor groupsOnly value={form.target} date={monthEnd((form.start || item.effectiveFrom).slice(0, 7))} onChange={(target) => set({ target })} />}
        <Actions primary={<button className="btn btn--primary" disabled={busy} onClick={() => void change()}>저장</button>} />
      </div>}
    </div>
  </Modal>;
}
