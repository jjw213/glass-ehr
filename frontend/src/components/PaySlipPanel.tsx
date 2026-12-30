import { useEffect, useState } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge } from './ui';
import type { PayslipApi, SlipStatus } from '../api/payslips';

/**
 * 급여 차수 '명세서' 탭(#421, 설계 8장): 확정본 단위 임금명세서 공개(공개 시각 지정)·공개 취소, 기재사항 점검
 * (근로기준법 제48조 제2항·시행령 제27조의2 — 빠진 것이 있으면 공개 전에 알리고 확인을 받는다), 직원 열람 현황.
 * 금액은 이 탭에 없다. 실제 차단·알림 발송은 서버가 한다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const dt = (s: string | null) => (s ? s.replace('T', ' ').slice(0, 16) : '—');

export function PaySlipPanel({ api, runId, canWrite, toast }: {
  api: PayslipApi; runId: number; canWrite: boolean; toast: (text: string) => void;
}) {
  const [st, setSt] = useState<SlipStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  const [publishAt, setPublishAt] = useState('');
  const [ack, setAck] = useState(false);

  useEffect(() => {
    let alive = true;
    setError(null);
    api.status(runId).then((s) => { if (alive) setSt(s); }, (e) => { if (alive) { setSt(null); setError(errText(e, '명세서 상태를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, runId, reload]);

  const act = async (fn: () => Promise<SlipStatus>, done: string) => {
    setBusy(true);
    setError(null);
    try {
      setSt(await fn());
      setAck(false);
      toast(done);
    } catch (e) {
      setError(errText(e, '처리하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  if (!st) return error ? <p className="badge badge--red" role="alert">{error}</p> : <p className="muted code-empty">불러오는 중이에요…</p>;
  const p = st.publish;
  const live = p?.active && p.current;
  const needAck = st.checks.length > 0;

  return (
    <div className="section-stack">
      <div className="btn-row">
        <p className="muted sm">
          {live ? (p.visible ? `공개 중 · ${dt(p.publishAt)}부터` : `공개 예약 · ${dt(p.publishAt)}`) : '공개 전'}
          {' · '}열람 {st.viewedCount}/{st.empCount}명
          {p && !p.current && p.active && ' · 공개한 뒤 확정본이 바뀌어 다시 공개해야 해요'}
        </p>
        <Actions>
          <button type="button" className="glass pill" disabled={busy} onClick={() => setReload((n) => n + 1)}><LuRefreshCw /> 새로 고침</button>
          {canWrite && live && (
            <button type="button" className="glass pill" disabled={busy} onClick={() => void act(() => api.cancel(runId), '명세서 공개를 취소했어요')}>공개 취소</button>
          )}
          {canWrite && !live && (
            <button type="button" className="btn btn--primary" disabled={busy || !st.publishable || (needAck && !ack)}
              onClick={() => void act(() => api.publish(runId, publishAt || null, ack), publishAt ? '명세서 공개를 예약했어요' : '명세서를 공개했어요')}>
              명세서 공개
            </button>
          )}
        </Actions>
      </div>
      {!st.publishable && <p className="muted sm" role="note">급여대장을 확정한 차수만 명세서를 공개할 수 있어요.</p>}
      {canWrite && !live && st.publishable && (
        <label className="field">
          <span className="muted sm">공개 시각(비우면 지금)</span>
          <input type="datetime-local" className="glass" value={publishAt} onChange={(e) => setPublishAt(e.target.value)} aria-label="공개 시각" />
        </label>
      )}
      {needAck && (
        <ul className="section-stack check-list notice-list" aria-label="기재사항 점검">
          {st.checks.map((c) => <li key={c.code}><Badge tone="amber">기재사항</Badge> {c.message} · {c.count}명</li>)}
          {canWrite && !live && (
            <li><label><input type="checkbox" checked={ack} onChange={(e) => setAck(e.target.checked)} /> 빠진 기재사항을 확인했어요</label></li>
          )}
        </ul>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {st.views.length === 0 ? <p className="muted code-empty">명세서 대상자가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="열람 현황">
            <thead><tr><th>사원</th><th>부서</th><th>처음 열람</th><th>마지막 열람</th><th>횟수</th></tr></thead>
            <tbody>
              {st.views.map((v) => (
                <tr key={v.empId}>
                  <td className="table__main">{v.empName} <span className="muted sm">{v.empNo}</span></td>
                  <td data-label="부서">{v.deptName ?? ''}</td>
                  <td data-label="처음 열람">{v.firstViewedAt ? dt(v.firstViewedAt) : <Badge>미열람</Badge>}</td>
                  <td data-label="마지막 열람">{dt(v.lastViewedAt)}</td>
                  <td data-label="횟수">{v.viewCount}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
