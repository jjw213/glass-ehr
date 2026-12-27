import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuPlus } from 'react-icons/lu';
import { Badge, DateField, Modal, Toggle, cx } from '../components/ui';
import { monthsText, validateBonusRule, type BonusRule, type BonusRuleApi, type BonusRuleSave } from '../api/bonusRules';
import type { PayItem } from '../api/payItems';
import { seoulToday } from '../api/employees';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const MONTHS = Array.from({ length: 12 }, (_, i) => i + 1);

/** 편집 창 값. 지급률은 입력 그대로(문자) 두고 저장할 때 숫자로. */
interface Form extends Omit<BonusRuleSave, 'ratePct'> { rate: string }

/**
 * 급여항목 관리 › 상여 규칙 탭(2026-12-27). 대상은 원장 금액(INPUT) 방식 지급 항목. 지급월 정기 차수 계산에서 그 달 입력이 없는
 * 사원에게 월 임금 × 지급률을 넣는다. 성과급처럼 사람마다 다른 금액은 급여 입력 › 파일로 올리기.
 */
export function BonusRuleTab({ api, items, toast, canWrite, canDelete, reload }: {
  api: BonusRuleApi; items: PayItem[]; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; reload: number;
}) {
  const [rules, setRules] = useState<BonusRule[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [mine, setMine] = useState(0);
  const [editing, setEditing] = useState<{ id: number | null; form: Form } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<BonusRule | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    api.list().then((r) => { if (alive) { setRules(r); setError(null); } },
      (e) => { if (alive) { setRules([]); setError(errText(e, '상여 규칙을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, reload, mine]);

  // 원장 금액 방식 지급 항목(코드별 하나)
  const choices = useMemo(() => {
    const m = new Map<string, PayItem>();
    for (const i of items) if (i.itemKind === 'PAY' && i.calcMethod === 'INPUT' && !m.has(i.itemCode)) m.set(i.itemCode, i);
    return [...m.values()];
  }, [items]);
  const nameOf = (code: string) => items.find((i) => i.itemCode === code)?.itemName ?? code;

  const openNew = () => {
    setFormError(null);
    setEditing({ id: null, form: { itemCode: choices[0]?.itemCode ?? '', ruleName: '', rate: '100', payMonths: [],
      effectiveFrom: seoulToday(), effectiveTo: null, use: true, memo: null } });
  };
  const openEdit = (r: BonusRule) => {
    setFormError(null);
    setEditing({ id: r.ruleId, form: { ...r, rate: String(r.ratePct) } });
  };
  const f = editing?.form;
  const set = (patch: Partial<Form>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));
  const toggleMonth = (m: number) => setEditing((e) => {
    if (!e) return e;
    const cur = e.form.payMonths;
    return { ...e, form: { ...e.form, payMonths: cur.includes(m) ? cur.filter((x) => x !== m) : [...cur, m] } };
  });

  async function save(ev: FormEvent) {
    ev.preventDefault();
    if (!editing || !f) return;
    const { rate, ...rest } = f;
    const req: BonusRuleSave = { ...rest, ratePct: Number(rate.trim()) };
    const msg = rate.trim() === '' ? '지급률을 써 주세요' : validateBonusRule(req);
    if (msg) { setFormError(msg); return; }
    setBusy(true);
    try {
      if (editing.id == null) await api.create(req); else await api.update(editing.id, req);
      toast('상여 규칙을 저장했어요');
      setEditing(null);
      setMine((n) => n + 1);
    } catch (e) {
      setFormError(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  }

  async function confirmDelete() {
    if (!deleting) return;
    setBusy(true);
    try {
      await api.remove(deleting.ruleId);
      toast('상여 규칙을 삭제했어요');
      setDeleting(null);
      setMine((n) => n + 1);
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="section-stack">
      <p className="muted sm" role="note">정기 급여를 계산할 때 지급월이면 그 달 입력이 없는 사원에게 <strong>월 임금 × 지급률</strong>을 넣어요(원 미만 절사).
        급여 입력에 금액이 있으면 그 금액이 먼저예요 — 사람마다 다른 성과급은 급여 입력 › 파일로 올리기를 쓰세요.</p>
      {canWrite && (
        <div className="btn-row">
          <button type="button" className="btn btn--primary" disabled={busy || choices.length === 0} onClick={openNew}><LuPlus /> 규칙 추가</button>
          {choices.length === 0 && <span className="muted sm">계산 방식이 '원장 금액'인 지급 항목을 먼저 만들어 주세요</span>}
        </div>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!rules || rules.length === 0 ? <p className="muted code-empty">{rules ? '등록된 상여 규칙이 없어요' : '불러오는 중이에요…'}</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="상여 규칙">
            <thead><tr><th>규칙</th><th>항목</th><th>지급률</th><th>지급월</th><th>적용 기간</th><th>사용</th><th /></tr></thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.ruleId} className={cx(!r.use && 'off')}>
                  <td className="table__main">{r.ruleName}{r.memo && <span className="muted sm"> {r.memo}</span>}</td>
                  <td data-label="항목">{nameOf(r.itemCode)} <span className="muted sm">{r.itemCode}</span></td>
                  <td data-label="지급률">월 임금 × {r.ratePct}%</td>
                  <td data-label="지급월">{monthsText(r.payMonths)}</td>
                  <td data-label="적용 기간">{r.effectiveFrom} ~ {r.effectiveTo ?? ''}</td>
                  <td data-label="사용">{r.use ? <Badge tone="green">사용</Badge> : <Badge>사용 안 함</Badge>}</td>
                  <td className="btn-row code-table__actions">
                    {canWrite && <button type="button" className="glass pill" disabled={busy} onClick={() => openEdit(r)}>수정</button>}
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(r)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id != null ? '상여 규칙 수정' : '상여 규칙 추가'}>
        {editing && f && (
          <form className="form" onSubmit={(e) => void save(e)} noValidate aria-label="상여 규칙 저장">
            <label className="field">
              <span className="field__label">급여항목</span>
              <select className="input" value={f.itemCode} onChange={(e) => set({ itemCode: e.target.value })} aria-label="상여 급여항목">
                {choices.map((i) => <option key={i.itemCode} value={i.itemCode}>{i.itemName} ({i.itemCode})</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">규칙 이름</span>
              <input className="input" value={f.ruleName} maxLength={100} onChange={(e) => set({ ruleName: e.target.value })} aria-label="규칙 이름" placeholder="정기상여" />
            </label>
            <label className="field">
              <span className="field__label">지급률(월 임금의 %)</span>
              <input className="input" inputMode="decimal" value={f.rate} onChange={(e) => set({ rate: e.target.value })} aria-label="지급률" />
            </label>
            <div className="field">
              <span className="field__label">지급월</span>
              <div className="btn-row month-picks" role="group" aria-label="지급월">
                {MONTHS.map((m) => (
                  <button key={m} type="button" className="glass pill" aria-pressed={f.payMonths.includes(m)}
                    onClick={() => toggleMonth(m)}>{m}월</button>
                ))}
              </div>
            </div>
            <label className="field">
              <span className="field__label">적용 시작일</span>
              <DateField value={f.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required />
            </label>
            <label className="field">
              <span className="field__label">적용 종료일</span>
              <DateField value={f.effectiveTo ?? ''} min={f.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v || null })} />
            </label>
            <label className="field">
              <span className="field__label">메모</span>
              <input className="input" value={f.memo ?? ''} maxLength={200} onChange={(e) => set({ memo: e.target.value })} aria-label="메모" />
            </label>
            <div className="field">
              <span className="field__label">사용 여부</span>
              <Toggle checked={f.use} onChange={(v) => set({ use: v })} label="상여 규칙 사용" />
            </div>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="상여 규칙 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.ruleName} 규칙을 삭제할까요? 이미 계산한 급여 결과는 바뀌지 않아요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
}
