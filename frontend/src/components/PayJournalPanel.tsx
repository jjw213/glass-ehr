import { useEffect, useState } from 'react';
import { Actions, Badge, Modal, Segmented } from './ui';
import { LINE_KIND_LABEL, UNIT_LABEL, type JournalHead, type JournalLine, type JournalView, type PayJournalApi } from '../api/payJournals';
import { saveFile } from '../api/employeeImport';

const won = (amount: number) => amount.toLocaleString('ko-KR');
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const tabs = ['검증', '생성된 전표', '생성 이력'] as const;

function LineTable({ lines, label }: { lines: JournalLine[]; label: string }) {
  return (
    <div className="table-wrap">
      <table className="code-table table--cards" aria-label={label}>
        <thead><tr><th>번호</th><th>계정과목</th><th>집계 단위</th><th>항목</th><th>차변</th><th>대변</th></tr></thead>
        <tbody>{lines.map((l) => <tr key={l.lineNo}>
          <td data-label="번호">{l.lineNo}</td>
          <td className="table__main">{l.accountCode}{l.accountName && <span className="muted sm"> {l.accountName}</span>}</td>
          <td data-label="집계 단위">{UNIT_LABEL[l.unitType]}{l.unitCode && ` · ${l.unitName ?? ''} ${l.unitCode}`}</td>
          <td data-label="항목"><Badge>{LINE_KIND_LABEL[l.kind]}</Badge> {l.itemName ?? l.itemCode}</td>
          <td data-label="차변" className="num">{l.side === 'D' ? `${won(l.amount)}원` : ''}</td>
          <td data-label="대변" className="num">{l.side === 'C' ? `${won(l.amount)}원` : ''}</td>
        </tr>)}</tbody>
      </table>
    </div>
  );
}

/** 급여 차수 › 전표 탭(#515): 확정본으로 분개 검증(차대·미매핑·대장 합계), 생성·취소·재생성 이력, 공통 엑셀. */
export function PayJournalPanel({ api, runId, canWrite, toast }: {
  api: PayJournalApi; runId: number; canWrite: boolean; toast: (text: string) => void;
}) {
  const [tab, setTab] = useState<typeof tabs[number]>('검증');
  const [view, setView] = useState<JournalView | null>(null);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState('');
  const [asking, setAsking] = useState<{ mode: 'regen' | 'cancel'; gen: number } | null>(null);
  const [reason, setReason] = useState('');

  useEffect(() => {
    let alive = true;
    api.view(runId).then((v) => { if (alive) { setView(v); setError(''); } },
      (e: unknown) => { if (alive) { setView(null); setError(errText(e, '전표를 불러오지 못했어요')); } })
      .finally(() => { if (alive) setBusy(false); });
    return () => { alive = false; };
  }, [api, runId, reload]);

  const refresh = () => { setBusy(true); setReload((n) => n + 1); };
  const active: JournalHead | undefined = view?.history.find((h) => h.status === 'GENERATED');

  async function run(action: () => Promise<unknown>, done: string) {
    setBusy(true);
    setError('');
    try {
      await action();
      toast(done);
      setAsking(null);
      setReason('');
      refresh();
    } catch (e) {
      setBusy(false);
      setError(errText(e, '처리하지 못했어요'));
    }
  }
  const generate = () => (active ? setAsking({ mode: 'regen', gen: active.generation })
    : void run(() => api.generate(runId, null), '전표를 만들었어요'));
  const submitReason = () => {
    if (!asking) return;
    const why = reason.trim();
    void (asking.mode === 'regen' ? run(() => api.generate(runId, why), '전표를 다시 만들었어요')
      : run(() => api.cancel(runId, asking.gen, why), '전표를 취소했어요'));
  };
  const download = async (gen: number) => {
    setBusy(true);
    setError('');
    try {
      saveFile(await api.export(runId, gen));
    } catch (e) {
      setError(errText(e, '엑셀을 만들지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const d = view?.draft;
  return (
    <div className="section-stack" aria-busy={busy}>
      <Segmented small options={tabs} value={tab} onChange={setTab} label="전표 상세" />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <Actions primary={view && canWrite && tab === '검증' &&
        <button className="btn btn--primary" type="button" disabled={busy || !d || d.issues.length > 0} onClick={generate}>
          {active ? '재생성' : '전표 생성'}
        </button>}>
        <button className="glass pill" type="button" disabled={busy} onClick={refresh}>새로 고침</button>
        {active && tab === '생성된 전표' && <button className="glass pill" type="button" disabled={busy}
          onClick={() => void download(active.generation)}>공통 엑셀 내려받기</button>}
        {active && canWrite && tab === '생성된 전표' && <button className="glass pill" type="button" disabled={busy}
          onClick={() => setAsking({ mode: 'cancel', gen: active.generation })}>전표 취소</button>}
      </Actions>
      {busy && <p role="status" className="muted sm">처리 중이에요…</p>}

      {view && d && tab === '검증' && <>
        <p className="muted sm">확정 {view.confirmNo}회 · 지급일 {view.payDate} 기준 전표 기준으로 분개해요.
          {view.setting.accountingUnit && ` 회계단위 ${view.setting.accountingUnit}`}{view.setting.vendorCode && ` · 거래처 ${view.setting.vendorCode}`}</p>
        <p>{d.issues.length === 0 ? <Badge tone="green">검증 통과</Badge> : <Badge tone="red">생성 막음</Badge>}{' '}
          차변 {won(d.debitTotal)}원 · 대변 {won(d.creditTotal)}원</p>
        {view.activeStale && <p className="badge badge--amber" role="note">생성된 전표가 이전 확정본 기준이에요. 재생성해 주세요.</p>}
        {d.issues.length > 0 && <ul className="notice-list">
          {d.issues.map((i, n) => <li key={n}><Badge tone="red">{i.code === 'UNMAPPED' ? '미매핑' : i.code === 'NO_COST_CENTER' ? '코스트센터 없음'
            : i.code === 'LEDGER_MISMATCH' ? '대장 합계 불일치' : '차대 불일치'}</Badge>{i.message}</li>)}
        </ul>}
        {d.lines.length > 0 && <LineTable lines={d.lines} label="분개 초안" />}
      </>}

      {view && tab === '생성된 전표' && (!active ? <p className="muted">생성된 전표가 없어요.</p> : <>
        <p>{active.generation}차 생성 · 확정 {active.confirmNo}회 · 전표일 {active.journalDate} · 차변 {won(active.debitTotal)}원 = 대변 {won(active.creditTotal)}원</p>
        <LineTable lines={view.activeLines} label="생성된 분개" />
      </>)}

      {view && tab === '생성 이력' && (view.history.length === 0 ? <p className="muted">생성 이력이 없어요.</p> :
        <ul className="notice-list">{view.history.map((h) => <li key={h.generation}>
          <Badge tone={h.status === 'GENERATED' ? 'green' : undefined}>{h.generation}차 {h.status === 'GENERATED' ? '생성' : '취소'}</Badge>
          <span>{h.createdAt.replace('T', ' ').slice(0, 19)} · {h.createdBy} · 확정 {h.confirmNo}회 · {h.lineCount}줄 · {won(h.debitTotal)}원</span>
          {h.reason && <span className="muted sm">재생성 사유: {h.reason}</span>}
          {h.cancelledAt && <span className="muted sm">취소 {h.cancelledAt.replace('T', ' ').slice(0, 19)} · {h.cancelledBy} · {h.cancelReason}</span>}
        </li>)}</ul>)}

      <Modal open={asking !== null} onClose={() => setAsking(null)} title={asking?.mode === 'regen' ? '전표 재생성' : '전표 취소'}>
        {asking && (
          <div className="form">
            <p className="sm">{asking.mode === 'regen' ? `${asking.gen}차 전표를 취소 이력으로 남기고 새로 만들어요.` : `${asking.gen}차 전표를 취소해요. 이력은 지우지 않아요.`}</p>
            <label className="field"><span className="field__label">사유</span>
              <input className="input" value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} aria-label="전표 사유" /></label>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setAsking(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy || reason.trim().length < 2} onClick={submitReason}>
                {asking.mode === 'regen' ? '재생성' : '취소하기'}
              </button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
}
