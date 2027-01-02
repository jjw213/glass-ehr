import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal } from '../components/ui';
import { ANY_ITEM, KIND_LABEL, UNIT_LABEL, type EmployerMode, type JournalKind, type JournalOverview, type JournalRule, type JournalRuleSave,
  type JournalUnit, type PayJournalApi } from '../api/payJournals';
import { seoulToday } from '../api/employees';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const KINDS: JournalKind[] = ['PAY', 'DEDUCT', 'EMPLOYER', 'NET'];
const UNITS: JournalUnit[] = ['ENTER', 'SITE', 'COST'];
/** 항목 구분마다 쓰는 차대(백엔드 PayJournalService.validate 와 같음). */
const usesDebit = (k: JournalKind) => k === 'PAY' || k === 'EMPLOYER';
const usesCredit = (k: JournalKind) => k !== 'PAY';

/**
 * 급여항목 관리 › 전표 기준 탭(#515). 급여대장 항목(지급·공제·회사 부담·실지급액) → 계정과목·차대·집계 단위, 적용 기간.
 * 회계단위·거래처 코드는 고객사가 입력하는 법인 설정 칸이다.
 */
export function PayJournalRuleTab({ api, toast, canWrite, canDelete, reload }: {
  api: PayJournalApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; reload: number;
}) {
  const [data, setData] = useState<JournalOverview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [mine, setMine] = useState(0);
  const [editing, setEditing] = useState<{ id: number | null; form: JournalRuleSave } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<JournalRule | null>(null);
  const [setting, setSetting] = useState<{ accountingUnit: string; vendorCode: string; employerMode: EmployerMode }>(
    { accountingUnit: '', vendorCode: '', employerMode: 'INCLUDE' });
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    api.overview().then((d) => {
      if (!alive) return;
      setData(d);
      setSetting({ accountingUnit: d.setting.accountingUnit ?? '', vendorCode: d.setting.vendorCode ?? '',
        employerMode: d.setting.employerMode === 'EXCLUDE' ? 'EXCLUDE' : 'INCLUDE' });
      setError(null);
    }, (e) => { if (alive) { setData(null); setError(errText(e, '전표 기준을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, reload, mine]);

  const nameOf = (kind: JournalKind, code: string) => code === ANY_ITEM ? `${KIND_LABEL[kind]} 전체(기본)`
    : data?.candidates.find((c) => c.kind === kind && c.itemCode === code)?.itemName ?? '';
  const kinds = setting.employerMode === 'EXCLUDE' ? KINDS.filter((k) => k !== 'EMPLOYER') : KINDS;
  const f = editing?.form;
  const set = (patch: Partial<JournalRuleSave>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));
  const choices = (kind: JournalKind) => data?.candidates.filter((c) => c.kind === kind) ?? [];

  const openNew = () => {
    setFormError(null);
    setEditing({ id: null, form: { kind: 'PAY', itemCode: ANY_ITEM, debitAccount: '', debitName: '', creditAccount: null,
      creditName: null, unit: 'ENTER', effectiveFrom: seoulToday(), effectiveTo: null } });
  };
  const changeKind = (kind: JournalKind) => set({ kind, itemCode: kind === 'NET' ? 'NET' : ANY_ITEM,
    debitAccount: usesDebit(kind) ? f?.debitAccount ?? '' : null, debitName: usesDebit(kind) ? f?.debitName ?? '' : null,
    creditAccount: usesCredit(kind) ? f?.creditAccount ?? '' : null, creditName: usesCredit(kind) ? f?.creditName ?? '' : null });

  async function save(ev: FormEvent) {
    ev.preventDefault();
    if (!editing || !f) return;
    const blank = (s: string | null) => (s == null || s.trim() === '' ? null : s.trim());
    const req: JournalRuleSave = { ...f, itemCode: f.itemCode.trim(), debitAccount: blank(f.debitAccount), debitName: blank(f.debitName),
      creditAccount: blank(f.creditAccount), creditName: blank(f.creditName) };
    if (!req.itemCode) { setFormError('급여항목을 골라 주세요'); return; }
    if (usesDebit(req.kind) && !req.debitAccount) { setFormError('차변 계정과목을 써 주세요'); return; }
    if (usesCredit(req.kind) && !req.creditAccount) { setFormError('대변 계정과목을 써 주세요'); return; }
    if (!req.effectiveFrom) { setFormError('적용 시작일을 골라 주세요'); return; }
    setBusy(true);
    try {
      if (editing.id == null) await api.create(req); else await api.update(editing.id, req);
      toast('전표 기준을 저장했어요');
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
      toast('전표 기준을 삭제했어요');
      setDeleting(null);
      setMine((n) => n + 1);
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  }

  async function saveSetting() {
    setBusy(true);
    try {
      await api.saveSetting({ accountingUnit: setting.accountingUnit.trim() || null, vendorCode: setting.vendorCode.trim() || null,
        employerMode: setting.employerMode });
      toast('전표 설정을 저장했어요');
      setMine((n) => n + 1);
    } catch (e) {
      toast(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  }

  const account = (code: string | null, name: string | null) => (code ? <>{code}{name && <span className="muted sm"> {name}</span>}</> : '—');

  return (
    <div className="section-stack">
      <p className="muted sm" role="note">구분(지급·공제·회사 부담)마다 '전체(기본)' 계정을 한 번 정하고, 다른 계정을 쓰는 항목만 따로 추가해요(회사 회계 정책).
        지급은 차변, 공제·실지급액은 대변, 회사 부담은 차변(비용)·대변(미지급) 둘 다 써요. 같은 계정은 전표에서 한 줄로 합쳐져요.
        적용 기간은 차수 지급일로 찾고, 기준이 없는 항목이 있으면 전표를 만들 수 없어요.</p>
      <div className="form-grid">
        <label className="field"><span className="field__label">회계단위 코드</span>
          <input className="input" value={setting.accountingUnit} maxLength={30} disabled={!canWrite}
            onChange={(e) => setSetting((s) => ({ ...s, accountingUnit: e.target.value }))} aria-label="회계단위 코드" /></label>
        <label className="field"><span className="field__label">거래처 코드</span>
          <input className="input" value={setting.vendorCode} maxLength={30} disabled={!canWrite}
            onChange={(e) => setSetting((s) => ({ ...s, vendorCode: e.target.value }))} aria-label="거래처 코드" /></label>
        <label className="field"><span className="field__label">회사 부담분(4대보험 회사분 등)</span>
          <select className="input" value={setting.employerMode} disabled={!canWrite} aria-label="회사 부담분"
            onChange={(e) => setSetting((s) => ({ ...s, employerMode: e.target.value as EmployerMode }))}>
            <option value="INCLUDE">급여 전표에 함께 잡기</option>
            <option value="EXCLUDE">빼기(공단 납부 때 따로 처리)</option>
          </select></label>
      </div>
      {canWrite && (
        <Actions primary={<button type="button" className="btn btn--primary" disabled={busy || !data} onClick={openNew}><LuPlus /> 기준 추가</button>}>
          <button type="button" className="glass pill" disabled={busy || !data} onClick={() => void saveSetting()}>설정 저장</button>
        </Actions>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!data || data.rules.length === 0 ? <p className="muted code-empty">{data ? '등록된 전표 기준이 없어요' : '불러오는 중이에요…'}</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="전표 기준">
            <thead><tr><th>항목</th><th>차변</th><th>대변</th><th>집계 단위</th><th>적용 기간</th><th /></tr></thead>
            <tbody>
              {data.rules.map((r) => (
                <tr key={r.ruleId}>
                  <td className="table__main"><Badge>{KIND_LABEL[r.kind]}</Badge> {nameOf(r.kind, r.itemCode)} {r.itemCode !== ANY_ITEM && <span className="muted sm">{r.itemCode}</span>}</td>
                  <td data-label="차변">{account(r.debitAccount, r.debitName)}</td>
                  <td data-label="대변">{account(r.creditAccount, r.creditName)}</td>
                  <td data-label="집계 단위">{UNIT_LABEL[r.unit]}</td>
                  <td data-label="적용 기간">{r.effectiveFrom} ~ {r.effectiveTo ?? ''}</td>
                  <td className="btn-row code-table__actions">
                    {canWrite && <button type="button" className="glass pill" disabled={busy} onClick={() => { setFormError(null); setEditing({ id: r.ruleId, form: { ...r } }); }}>수정</button>}
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(r)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id != null ? '전표 기준 수정' : '전표 기준 추가'}>
        {editing && f && (
          <form className="form" onSubmit={(e) => void save(e)} noValidate aria-label="전표 기준 저장">
            <label className="field"><span className="field__label">항목 구분</span>
              <select className="input" value={f.kind} onChange={(e) => changeKind(e.target.value as JournalKind)} aria-label="항목 구분">
                {kinds.map((k) => <option key={k} value={k}>{KIND_LABEL[k]}</option>)}
              </select></label>
            {f.kind !== 'NET' && <label className="field"><span className="field__label">급여항목</span>
              {choices(f.kind).length > 0 || f.itemCode === ANY_ITEM ? (
                <select className="input" value={f.itemCode} onChange={(e) => set({ itemCode: e.target.value })} aria-label="전표 급여항목">
                  <option value={ANY_ITEM}>{KIND_LABEL[f.kind]} 전체(기본) — 따로 정하지 않은 항목 모두</option>
                  {f.itemCode !== ANY_ITEM && !choices(f.kind).some((c) => c.itemCode === f.itemCode) && <option value={f.itemCode}>{f.itemCode || '선택'}</option>}
                  {choices(f.kind).map((c) => <option key={c.itemCode} value={c.itemCode}>{c.itemName} ({c.itemCode})</option>)}
                </select>
              ) : (
                <input className="input" value={f.itemCode} maxLength={50} placeholder="확정 대장이 없어 코드를 직접 써요"
                  onChange={(e) => set({ itemCode: e.target.value.toUpperCase() })} aria-label="전표 급여항목" />
              )}</label>}
            {usesDebit(f.kind) && <div className="form-grid">
              <label className="field"><span className="field__label">차변 계정과목</span>
                <input className="input" value={f.debitAccount ?? ''} maxLength={30} onChange={(e) => set({ debitAccount: e.target.value })} aria-label="차변 계정과목" /></label>
              <label className="field"><span className="field__label">차변 계정 이름</span>
                <input className="input" value={f.debitName ?? ''} maxLength={100} onChange={(e) => set({ debitName: e.target.value })} aria-label="차변 계정 이름" /></label>
            </div>}
            {usesCredit(f.kind) && <div className="form-grid">
              <label className="field"><span className="field__label">대변 계정과목</span>
                <input className="input" value={f.creditAccount ?? ''} maxLength={30} onChange={(e) => set({ creditAccount: e.target.value })} aria-label="대변 계정과목" /></label>
              <label className="field"><span className="field__label">대변 계정 이름</span>
                <input className="input" value={f.creditName ?? ''} maxLength={100} onChange={(e) => set({ creditName: e.target.value })} aria-label="대변 계정 이름" /></label>
            </div>}
            <label className="field"><span className="field__label">집계 단위</span>
              <select className="input" value={f.unit} onChange={(e) => set({ unit: e.target.value as JournalUnit })} aria-label="집계 단위">
                {UNITS.map((u) => <option key={u} value={u}>{UNIT_LABEL[u]}</option>)}
              </select></label>
            <label className="field"><span className="field__label">적용 시작일</span>
              <DateField value={f.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required /></label>
            <label className="field"><span className="field__label">적용 종료일</span>
              <DateField value={f.effectiveTo ?? ''} min={f.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v || null })} /></label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="전표 기준 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{KIND_LABEL[deleting.kind]} {deleting.itemCode === ANY_ITEM ? '전체(기본)' : deleting.itemCode} 기준을 삭제할까요? 이미 만든 전표는 바뀌지 않아요.</p>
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
