import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuPlus } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal } from '../components/ui';
import { LEAVE_RATE_METHODS, validateLeaveRate, type LeaveRate, type LeaveRateApi, type LeaveRateSave, type LeaveType } from '../api/leaveRates';
import type { PayItem } from '../api/payItems';
import { seoulToday } from '../api/employees';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/** 편집 창 값. 지급률은 입력 그대로(문자) 두고 저장할 때 숫자로. */
interface Form extends Omit<LeaveRateSave, 'ratePct'> { rate: string }

/**
 * 급여항목 관리 › 휴직 지급률 탭(#571). 휴직 유형 × 지급 항목(임금·고정 수당·계산식)마다 휴직 기간에 줄 비율과 적용 기간.
 * 급여 계산은 입퇴사 일할·#494 휴직 처리 뒤 그 휴직 날들을 월 금액 × 지급률로 바꾸고 계산 근거에 남긴다.
 */
export function LeaveRateTab({ api, items, toast, canWrite, canDelete, reload }: {
  api: LeaveRateApi; items: PayItem[]; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; reload: number;
}) {
  const [rules, setRules] = useState<LeaveRate[] | null>(null);
  const [types, setTypes] = useState<LeaveType[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [mine, setMine] = useState(0);
  const [editing, setEditing] = useState<{ id: number | null; form: Form } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<LeaveRate | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    api.list().then((r) => { if (alive) { setRules(r.rules); setTypes(r.leaveTypes); setError(null); } },
      (e) => { if (alive) { setRules([]); setError(errText(e, '휴직 지급률을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, reload, mine]);

  // 월 금액을 일할하는 지급 항목(코드별 하나)
  const choices = useMemo(() => {
    const m = new Map<string, PayItem>();
    for (const i of items) {
      if (i.itemKind === 'PAY' && (LEAVE_RATE_METHODS as readonly string[]).includes(i.calcMethod) && !m.has(i.itemCode)) m.set(i.itemCode, i);
    }
    return [...m.values()];
  }, [items]);
  const nameOf = (code: string) => items.find((i) => i.itemCode === code)?.itemName ?? code;
  const parental = (code: string) => types.find((t) => t.code === code)?.parental ?? false;

  const openNew = () => {
    setFormError(null);
    setEditing({ id: null, form: { leaveTypeCode: types[0]?.code ?? '', itemCode: choices[0]?.itemCode ?? '', rate: '0',
      effectiveFrom: seoulToday(), effectiveTo: null, memo: null } });
  };
  const openEdit = (r: LeaveRate) => {
    setFormError(null);
    setEditing({ id: r.ruleId, form: { leaveTypeCode: r.leaveTypeCode, itemCode: r.itemCode, rate: String(r.ratePct),
      effectiveFrom: r.effectiveFrom, effectiveTo: r.effectiveTo, memo: r.memo } });
  };
  const f = editing?.form;
  const set = (patch: Partial<Form>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));

  async function save(ev: FormEvent) {
    ev.preventDefault();
    if (!editing || !f) return;
    const { rate, ...rest } = f;
    const req: LeaveRateSave = { ...rest, ratePct: Number(rate.trim()) };
    const msg = rate.trim() === '' ? '지급률을 써 주세요' : validateLeaveRate(req);
    if (msg) { setFormError(msg); return; }
    setBusy(true);
    try {
      if (editing.id == null) await api.create(req); else await api.update(editing.id, req);
      toast('휴직 지급률을 저장했어요');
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
      toast('휴직 지급률을 삭제했어요');
      setDeleting(null);
      setMine((n) => n + 1);
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  }

  const blocked = choices.length === 0 ? "계산 방식이 '임금·고정 수당·계산식'인 지급 항목을 먼저 만들어 주세요"
    : types.length === 0 ? '인사 공통코드에 휴직 유형을 먼저 등록해 주세요' : null;

  return (
    <div className="section-stack">
      <p className="muted sm" role="note">휴직 날에 줄 비율을 휴직 유형·항목별로 정해요(회사 규정). 급여 계산은 입사·퇴사 일할과 휴직 처리 뒤
        그 휴직 날들을 <strong>월 금액 × 휴직 일수 ÷ 달력 일수 × 지급률</strong>로 바꾸고, 원 미만은 마지막에 한 번 버려요.
        규칙이 없으면 육아휴직은 무급, 다른 휴직은 일할 항목에서만 빠져요.</p>
      {canWrite && (
        <Actions primary={<button type="button" className="btn btn--primary" disabled={busy || blocked !== null} onClick={openNew}><LuPlus /> 지급률 추가</button>}>
          {blocked && <span className="muted sm">{blocked}</span>}
        </Actions>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!rules || rules.length === 0 ? <p className="muted code-empty">{rules ? '등록된 휴직 지급률이 없어요' : '불러오는 중이에요…'}</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="휴직 지급률">
            <thead><tr><th>휴직 유형</th><th>항목</th><th>지급률</th><th>적용 기간</th><th /></tr></thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.ruleId}>
                  <td className="table__main">{r.leaveTypeName}{parental(r.leaveTypeCode) && <> <Badge tone="blue">법정(육아)</Badge></>}
                    {r.memo && <span className="muted sm"> {r.memo}</span>}</td>
                  <td data-label="항목">{nameOf(r.itemCode)} <span className="muted sm">{r.itemCode}</span></td>
                  <td data-label="지급률">{r.ratePct}%</td>
                  <td data-label="적용 기간">{r.effectiveFrom} ~ {r.effectiveTo ?? ''}</td>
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

      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id != null ? '휴직 지급률 수정' : '휴직 지급률 추가'}>
        {editing && f && (
          <form className="form" onSubmit={(e) => void save(e)} noValidate aria-label="휴직 지급률 저장">
            <label className="field">
              <span className="field__label">휴직 유형</span>
              <select className="input" value={f.leaveTypeCode} onChange={(e) => set({ leaveTypeCode: e.target.value })} aria-label="휴직 유형">
                {types.map((t) => <option key={t.code} value={t.code}>{t.name} ({t.code})</option>)}
              </select>
            </label>
            {parental(f.leaveTypeCode) && (
              <p className="muted sm" role="note">육아휴직은 법정 휴직이라 기본은 무급이에요. 여기 지급률은 회사가 추가로 주는 금액에만 써요.</p>
            )}
            <label className="field">
              <span className="field__label">급여항목</span>
              <select className="input" value={f.itemCode} onChange={(e) => set({ itemCode: e.target.value })} aria-label="휴직 지급률 급여항목">
                {choices.map((i) => <option key={i.itemCode} value={i.itemCode}>{i.itemName} ({i.itemCode})</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">지급률(휴직 날 월 금액의 %)</span>
              <input className="input" inputMode="decimal" value={f.rate} onChange={(e) => set({ rate: e.target.value })} aria-label="지급률" />
            </label>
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
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="휴직 지급률 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.leaveTypeName} · {nameOf(deleting.itemCode)} 지급률을 삭제할까요? 이미 계산한 급여 결과는 바뀌지 않아요.</p>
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
