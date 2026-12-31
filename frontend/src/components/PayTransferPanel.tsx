import { useEffect, useState } from 'react';
import { Actions, Badge, Segmented } from './ui';
import { payTransfers, type TransferView } from '../api/payTransfers';
import { saveFile } from '../api/employeeImport';

const won = (amount: number) => amount.toLocaleString('ko-KR');
const tabs = ['지급액 대사', '생성 이력'] as const;

export function PayTransferPanel({ runId, canWrite, toast }: {
  runId: number; canWrite: boolean; toast: (text: string) => void;
}) {
  const [tab, setTab] = useState<typeof tabs[number]>('지급액 대사');
  const [view, setView] = useState<TransferView | null>(null);
  const [excluded, setExcluded] = useState<number[]>([]);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState('');

  useEffect(() => {
    let alive = true;
    payTransfers.preview(runId, excluded).then((v) => {
      if (alive) setView(v);
    }, (e: unknown) => {
      if (alive) {
        setView(null);
        setError(e instanceof Error ? e.message : '대사 결과를 불러오지 못했어요');
      }
    }).finally(() => { if (alive) setBusy(false); });
    return () => { alive = false; };
  }, [runId, excluded]);

  const reload = (ids: number[]) => {
    setError('');
    setBusy(true);
    setExcluded(ids);
  };
  const download = async () => {
    if (!view || busy) return;
    setBusy(true);
    setError('');
    try {
      saveFile(await payTransfers.export(runId, excluded, view.revision, reason.trim()));
      toast('은행이체 엑셀을 만들었어요');
      setReason('');
      reload([...excluded]);
    } catch (e) {
      setBusy(false);
      setError(e instanceof Error ? e.message : '이체 파일을 만들지 못했어요');
    }
  };

  const sent = view?.rows.filter((r) => !r.reason).length ?? 0;
  return (
    <div className="section-stack" aria-busy={busy}>
      <Segmented small options={tabs} value={tab} onChange={setTab} label="은행이체 상세" />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {view && tab === '지급액 대사' && <>
        <p className="muted sm">확정 {view.confirmNo}회 · 지급일 {view.payDate} 기준 · 이체 대상의 계좌 원문은 엑셀에만 포함돼요.</p>
        <p><Badge tone="green">대사 일치</Badge> 이체 {sent}건 {won(view.sentTotal)}원 + 제외 {view.rows.length - sent}건 {won(view.excludedTotal)}원 = 확정 실지급 {won(view.netTotal)}원</p>
        {!!Object.keys(view.byReason).length && <ul className="notice-list">
          {Object.entries(view.byReason).map(([why, amount]) => <li key={why}><Badge>{why}</Badge>{won(amount)}원</li>)}
        </ul>}
        {canWrite && <label className="field"><span className="field__label">다운로드 사유</span>
          <input className="glass" value={reason} maxLength={200} placeholder="계좌번호 등 개인정보는 입력하지 마세요"
            onChange={(e) => setReason(e.target.value)} /></label>}
      </>}
      <Actions>
        <button className="glass pill" type="button" disabled={busy} onClick={() => reload([...excluded])}>새로 고침</button>
        {view && canWrite && tab === '지급액 대사' &&
          <button className="btn btn--primary" type="button" disabled={busy || reason.trim().length < 2} onClick={() => void download()}>
            공통 엑셀 내려받기
          </button>}
      </Actions>
      {busy && <p role="status" className="muted sm">처리 중이에요…</p>}
      {!view && error && excluded.length > 0 && <Actions><button className="glass pill" type="button" disabled={busy}
        onClick={() => reload([])}>담당자 제외 초기화</button></Actions>}
      {view && tab === '지급액 대사' && <div className="table-wrap">
        <table className="code-table table--cards" aria-label="은행이체 대상">
          <thead><tr><th>사원</th><th>은행 코드</th><th>계좌</th><th>예금주</th><th>실지급액</th><th>이체 여부</th><th>경고</th></tr></thead>
          <tbody>{view.rows.map((r) => <tr key={r.empId}>
            <td className="table__main">{r.empName} · {r.empNo}</td>
            <td data-label="은행 코드">{r.bank || '—'}</td><td data-label="계좌">{r.masked || '—'}</td>
            <td data-label="예금주">{r.holder || '—'}</td><td data-label="실지급액" className="num">{won(r.net)}원</td>
            <td data-label="이체 여부">{canWrite && (!r.reason || r.reason === '담당자 제외') ?
              <label><input type="checkbox" disabled={busy} checked={excluded.includes(r.empId)}
                aria-label={`${r.empNo} 담당자 제외`} onChange={(e) => reload(e.target.checked ?
                  [...excluded, r.empId] : excluded.filter((id) => id !== r.empId))} /> {r.reason ?? '이체 예정 · 제외하기'}</label> :
              r.reason || '이체 예정'}</td>
            <td data-label="경고">{r.warnings.length ? r.warnings.map((w) => <Badge key={w} tone="amber">{w}</Badge>) : '—'}</td>
          </tr>)}</tbody>
        </table>
      </div>}
      {view && tab === '생성 이력' && (view.history.length === 0 ? <p className="muted">생성 이력이 없어요.</p> :
        <ul className="notice-list">{view.history.map((h) => <li key={h.generation}>
          <Badge>{h.generation}차 생성</Badge>
          <span>{h.createdAt.replace('T', ' ').slice(0, 19)} · {h.createdBy} · 확정 {h.confirmNo}회</span>
          <span>이체 {h.sentCount}건 {won(h.sentTotal)}원 · 제외 {h.excludedCount}건 {won(h.excludedTotal)}원 · 실지급 {won(h.netTotal)}원</span>
          <span className="muted sm">SHA-256 {h.fileHash}</span>
        </li>)}</ul>)}
    </div>
  );
}
