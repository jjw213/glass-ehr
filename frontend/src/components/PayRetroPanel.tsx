import { useEffect, useMemo, useState } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal, MoneyInput, MonthField, Segmented } from './ui';
import { EmployeePicker } from './EmployeePicker';
import { employeeSearchApi, type EmployeeSearchApi, type EmployeeSearchItem } from '../api/employeeSearch';
import {
  RETRO_WAGE_LABEL,
  type PayRetroApi, type RetroBatch, type RetroEmpMonth, type RetroItemOption, type RetroPreview, type RetroRequest, type RetroSetting,
  type RetroWageType,
} from '../api/payRetro';

/**
 * 급여 차수 › 임금 인상 소급 탭(#511, 결정 #510·설계 10장). 정기·우리 계산 차수에서만 연다.
 * 대상 사원·인상 임금·기간을 고르면 확정본을 그대로 두고 모의 계산한 항목별 차액과 귀속월별 세액 차액을 보여 준다.
 * 반영하면 원래 귀속월별 소급분(과세·비과세) 원장 행을 이 차수에 넣고, 취소하면 그 건이 넣은 행만 되돌린다.
 * 막힘(귀속연도 다름·수기 소급 조정·다른 차수 반영 중 등)과 반영 가능 단계 판정은 서버가 한다.
 */
const SUB_TABS = ['재산정', '반영 이력', '소급분 항목'] as const;
type SubTab = typeof SUB_TABS[number];
const won = (n: number) => n.toLocaleString('ko-KR');
const signed = (n: number) => (n === 0 ? '0' : `${n > 0 ? '+' : ''}${won(n)}`);
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const ym = (s: string) => (s.length === 6 ? `${s.slice(0, 4)}-${s.slice(4)}` : s);
interface WageDraft { wageType: RetroWageType; amount: string }

function RowsTable({ rows, names, label }: { rows: RetroEmpMonth[]; names: Map<number, EmployeeSearchItem>; label: string }) {
  return (
    <div className="table-wrap">
      <table className="code-table table--cards" aria-label={label}>
        <thead><tr><th>사원</th><th>귀속월</th><th>항목별 차액</th><th className="num">과세 차액</th><th className="num">비과세 차액</th><th className="num">소득세 차액</th><th className="num">지방소득세 차액</th></tr></thead>
        <tbody>
          {rows.map((r) => {
            const e = names.get(r.empId);
            return (
              <tr key={`${r.empId}-${r.origMonth}`}>
                <td className="table__main">{e?.name ?? `#${r.empId}`} <span className="muted sm">{e?.empNo ?? ''}</span></td>
                <td data-label="귀속월">{ym(r.origMonth)}</td>
                <td data-label="항목별 차액">
                  {r.items.map((i) => (
                    <div key={i.itemCode} className="sm">
                      {i.itemName} {won(i.paid)} → {won(i.recalculated)} ({signed(i.diff)}){i.diffNontax !== 0 && <> <Badge>비과세 {signed(i.diffNontax)}</Badge></>}
                    </div>
                  ))}
                </td>
                <td className="num" data-label="과세 차액">{signed(r.taxableDiff)}</td>
                <td className="num" data-label="비과세 차액">{signed(r.nontaxDiff)}</td>
                <td className="num" data-label="소득세 차액">{signed(r.incomeTaxDiff)}</td>
                <td className="num" data-label="지방소득세 차액">{signed(r.localTaxDiff)}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}

export function PayRetroPanel({ api, runId, canWrite, toast, people = employeeSearchApi, onApplied }: {
  api: PayRetroApi; runId: number; canWrite: boolean; toast: (text: string) => void;
  /** 사원 이름표·표의 이름(테스트에서 바꿔 끼운다). */
  people?: EmployeeSearchApi;
  /** 반영·취소 뒤(원장이 바뀌어 다시 계산해야 함). */
  onApplied?: () => void;
}) {
  const [tab, setTab] = useState<SubTab>('재산정');
  const [effectiveFrom, setEffectiveFrom] = useState('');
  const [toMonth, setToMonth] = useState('');
  const [empIds, setEmpIds] = useState<number[]>([]);
  const [wages, setWages] = useState<Record<number, WageDraft>>({});
  const [names, setNames] = useState<Map<number, EmployeeSearchItem>>(new Map());
  const [preview, setPreview] = useState<RetroPreview | null>(null);
  const [batches, setBatches] = useState<RetroBatch[]>([]);
  const [setting, setSetting] = useState<RetroSetting>({ taxableItem: null, nontaxItem: null });
  const [options, setOptions] = useState<RetroItemOption[]>([]);
  const [reason, setReason] = useState('');
  const [canceling, setCanceling] = useState<RetroBatch | null>(null);
  const [cancelReason, setCancelReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    Promise.all([api.batches(runId), api.setting(), api.settingItems()]).then(([b, s, o]) => {
      if (alive) { setBatches(b); setSetting(s); setOptions(o); }
    }, (e) => { if (alive) setError(errText(e, '소급 정보를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, runId, reload]);

  // 표와 이름표에 보일 이름. 고른 사원과 이력에 나오는 사원을 함께 받는다.
  const wantIds = useMemo(() => [...new Set([...empIds, ...batches.flatMap((b) => b.rows.map((r) => r.empId))])], [empIds, batches]);
  useEffect(() => {
    const missing = wantIds.filter((id) => !names.has(id));
    if (missing.length === 0) return;
    let alive = true;
    people.byIds(missing).then((list) => {
      if (alive) setNames((m) => { const n = new Map(m); list.forEach((e) => n.set(e.empId, e)); return n; });
    }, () => {});
    return () => { alive = false; };
  }, [people, wantIds, names]);

  const run = async (fn: () => Promise<void>, fallback: string) => {
    setBusy(true);
    setError(null);
    try { await fn(); } catch (e) { setError(errText(e, fallback)); } finally { setBusy(false); }
  };

  const pickEmps = (ids: number[]) => {
    setEmpIds(ids);
    setWages((w) => Object.fromEntries(ids.map((id) => [id, w[id] ?? { wageType: 'MONTHLY', amount: '' }])));
    setPreview(null);
  };
  const setWage = (id: number, patch: Partial<WageDraft>) => { setWages((w) => ({ ...w, [id]: { ...w[id], ...patch } })); setPreview(null); };

  const request = (): RetroRequest => {
    if (!effectiveFrom) throw new Error('인상 적용일을 골라 주세요');
    if (!toMonth) throw new Error('재산정할 마지막 귀속월을 골라 주세요');
    if (empIds.length === 0) throw new Error('대상 사원을 골라 주세요');
    const employees = empIds.map((id) => {
      const w = wages[id];
      const amount = Number(w?.amount ?? '');
      if (!w?.amount || !Number.isSafeInteger(amount) || amount <= 0) throw new Error(`${names.get(id)?.name ?? '사원'}의 인상 임금을 적어 주세요`);
      return { empId: id, wageType: w.wageType, amount };
    });
    return { effectiveFrom, toMonth, employees, reason: reason.trim() };
  };

  const doPreview = () => run(async () => setPreview(await api.preview(runId, request())), '차액을 계산하지 못했어요');
  const doApply = () => run(async () => {
    if (!reason.trim()) throw new Error('반영 근거(예: 2026년 임금협약)를 적어 주세요');
    await api.apply(runId, request());
    toast('소급 차액을 이 차수에 반영했어요. 다시 계산해 주세요');
    setPreview(null); setReason(''); setTab('반영 이력'); setReload((n) => n + 1);
    onApplied?.();
  }, '소급 차액을 반영하지 못했어요');
  const doCancel = () => run(async () => {
    if (!canceling) return;
    if (!cancelReason.trim()) throw new Error('취소 사유를 적어 주세요');
    await api.cancel(runId, canceling.batchId, cancelReason.trim());
    toast('소급 반영을 취소했어요. 다시 계산해 주세요');
    setCanceling(null); setCancelReason(''); setReload((n) => n + 1);
    onApplied?.();
  }, '소급 반영을 취소하지 못했어요');
  const saveSetting = () => run(async () => {
    setSetting(await api.saveSetting(setting));
    toast('소급분 항목을 저장했어요');
  }, '소급분 항목을 저장하지 못했어요');

  const p = preview;
  const settingMissing = !setting.taxableItem || !setting.nontaxItem;
  const itemSelect = (key: keyof RetroSetting, label: string) => (
    <label className="field"><span className="field__label">{label}</span>
      <select className="input" aria-label={label} value={setting[key] ?? ''} disabled={!canWrite || busy}
        onChange={(e) => setSetting({ ...setting, [key]: e.target.value || null })}>
        <option value="">항목 고르기</option>
        {options.map((o) => <option key={o.itemCode} value={o.itemCode}>{o.itemName} ({o.itemCode})</option>)}
      </select>
    </label>
  );

  return (
    <div className="section-stack">
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <Segmented small options={SUB_TABS} value={tab} onChange={setTab} label="소급 탭" />

      {tab === '재산정' && (
        <div className="section-stack">
          <p className="muted sm" role="note">확정된 달은 그대로 두고 인상 임금으로 다시 계산한 차액만 보여 줘요. 소득세는 원래 귀속월마다 다시 계산한 차액을 이 차수에서 원천징수해요. 같은 귀속연도만 반영할 수 있어요.</p>
          {settingMissing && <p><Badge tone="amber">설정 필요</Badge> 소급분 항목 탭에서 소급분(과세)·소급분(비과세) 원장 항목을 먼저 지정해 주세요.</p>}
          <div className="btn-row" role="group" aria-label="소급 기간">
            <label className="field"><span className="field__label">인상 적용일(매월 1일)</span>
              <DateField value={effectiveFrom} onChange={(v) => { setEffectiveFrom(v); setPreview(null); }} aria-label="인상 적용일" />
            </label>
            <label className="field"><span className="field__label">마지막 귀속월</span>
              <MonthField value={toMonth} onChange={(v) => { setToMonth(v); setPreview(null); }} aria-label="마지막 귀속월" />
            </label>
          </div>
          <EmployeePicker label="대상 사원" value={empIds} onChange={pickEmps} api={people} includeRetired />
          {empIds.length > 0 && (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="인상 임금">
                <thead><tr><th>사원</th><th>임금 종류</th><th>인상 임금(원)</th></tr></thead>
                <tbody>
                  {empIds.map((id) => (
                    <tr key={id}>
                      <td className="table__main">{names.get(id)?.name ?? `#${id}`} <span className="muted sm">{names.get(id)?.empNo ?? ''}</span></td>
                      <td data-label="임금 종류">
                        <select className="input" aria-label={`${names.get(id)?.name ?? id} 임금 종류`} value={wages[id]?.wageType ?? 'MONTHLY'}
                          onChange={(e) => setWage(id, { wageType: e.target.value as RetroWageType })}>
                          {(Object.keys(RETRO_WAGE_LABEL) as RetroWageType[]).map((k) => <option key={k} value={k}>{RETRO_WAGE_LABEL[k]}</option>)}
                        </select>
                      </td>
                      <td data-label="인상 임금(원)">
                        <MoneyInput aria-label={`${names.get(id)?.name ?? id} 인상 임금`} value={wages[id]?.amount ?? ''} onChange={(v) => setWage(id, { amount: v })} />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <Actions primary={
            <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void doPreview()}>차액 미리보기</button>
          } />
          {p && (
            <div className="section-stack" aria-label="소급 미리보기">
              <div className="btn-row" aria-label="소급 합계">
                <Badge tone="blue">지급 차액 {signed(p.totalPay)}원</Badge>
                <Badge>소득세 차액 {signed(p.totalIncomeTax)}원</Badge>
                <Badge>지방소득세 차액 {signed(p.totalLocalTax)}원</Badge>
              </div>
              {(p.blockers.length > 0 || p.notes.length > 0) && (
                <ul className="notice-list" aria-label="소급 막힘과 안내">
                  {p.blockers.map((b) => <li key={b}><Badge tone="red">반영 막음</Badge> {b}</li>)}
                  {p.notes.map((n) => <li key={n}><Badge tone="amber">수기 처리</Badge> {n}</li>)}
                </ul>
              )}
              {p.rows.length === 0 ? <p className="muted code-empty">반영할 소급 차액이 없어요</p> : <RowsTable rows={p.rows} names={names} label="소급 차액" />}
              {canWrite && p.blockers.length === 0 && p.rows.length > 0 && (
                <div className="btn-row" role="group" aria-label="소급 반영">
                  <label className="field"><span className="field__label">반영 근거</span>
                    <input className="input" aria-label="반영 근거" maxLength={200} value={reason} placeholder="예: 2026년 임금협약"
                      onChange={(e) => setReason(e.target.value)} />
                  </label>
                  <Actions primary={
                    <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void doApply()}>이 차수에 반영</button>
                  } />
                </div>
              )}
            </div>
          )}
        </div>
      )}

      {tab === '반영 이력' && (
        <div className="section-stack">
          <Actions>
            <button type="button" className="glass pill" disabled={busy} onClick={() => setReload((n) => n + 1)}><LuRefreshCw aria-hidden /> 새로 고침</button>
          </Actions>
          {batches.length === 0 ? <p className="muted code-empty">이 차수에 반영한 소급이 없어요</p> : batches.map((b) => (
            <div key={b.batchId} className="section-stack" aria-label={`소급 반영 ${b.batchId}`}>
              <div className="btn-row">
                <p className="sm">
                  <Badge tone={b.status === 'APPLIED' ? 'green' : undefined}>{b.status === 'APPLIED' ? '반영 중' : '취소됨'}</Badge>
                  {` 적용일 ${b.effectiveFrom} ~ ${ym(b.toMonth)} · ${b.reason} · ${b.createdBy} ${b.createdAt.replace('T', ' ').slice(0, 16)}`}
                </p>
                {canWrite && b.status === 'APPLIED' && (
                  <Actions>
                    <button type="button" className="glass pill" disabled={busy} onClick={() => { setCancelReason(''); setCanceling(b); }}>반영 취소</button>
                  </Actions>
                )}
              </div>
              <RowsTable rows={b.rows} names={names} label={`소급 반영 ${b.batchId} 내역`} />
            </div>
          ))}
        </div>
      )}

      {tab === '소급분 항목' && (
        <div className="section-stack">
          <p className="muted sm" role="note">법인 설정이에요. 지급 항목 중 계산 방식이 원장 금액인 항목만 고를 수 있어요. 비과세 항목에는 귀속월 한도로 다시 판정한 비과세 차액의 합계만 들어가요.</p>
          {options.length === 0 && <p className="muted code-empty">고를 수 있는 원장 금액 지급 항목이 없어요. 급여항목 관리에서 먼저 만들어 주세요.</p>}
          <div className="btn-row" role="group" aria-label="소급분 항목">
            {itemSelect('taxableItem', '소급분(과세)')}
            {itemSelect('nontaxItem', '소급분(비과세)')}
            {canWrite && <Actions primary={
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void saveSetting()}>저장</button>
            } />}
          </div>
        </div>
      )}

      <Modal open={!!canceling} onClose={() => setCanceling(null)} title="소급 반영 취소" locked={busy}>
        <div className="section-stack">
          <p className="muted sm">이 건이 넣은 소급분 원장 행만 취소해요. 다른 지급 행과 수기 조정은 그대로예요.</p>
          <label className="field"><span className="field__label">취소 사유</span>
            <input className="input" aria-label="취소 사유" maxLength={200} value={cancelReason} onChange={(e) => setCancelReason(e.target.value)} />
          </label>
          <Actions primary={<button type="button" className="btn btn--primary" disabled={busy} onClick={() => void doCancel()}>취소하기</button>} />
        </div>
      </Modal>
    </div>
  );
}
