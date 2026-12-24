import { useEffect, useState } from 'react';
import { LuDownload, LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Modal, Segmented } from './ui';
import { saveFile, type ImportBatch } from '../api/employeeImport';
import type { ExternalAttendanceApi, Recon, ReconCause } from '../api/externalAttendance';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const at = (t: string) => t.replace('T', ' ').slice(0, 16);
const signed = (n: number) => (n > 0 ? `+${n}` : String(n));
type ReconTab = '다른 칸' | '사원별 합계';
const TABS: readonly ReconTab[] = ['다른 칸', '사원별 합계'];
const causeTone = (c: ReconCause) => (c === 'UNKNOWN' || c === 'NO_SUMMARY' ? 'red' : 'amber');

/**
 * 근무 집계 대조표 (#358). 가져오기 묶음의 외부 값(소정·기본·연장·야간·휴일 분)과 지금 Glass HR 일별 집계가 다른 칸만 보여 줘요.
 * 서버가 볼 때마다 계산하므로(저장하지 않음) 집계를 다시 계산한 뒤 새로 고침하면 바로 반영돼요. 원인은 추정이에요.
 */
export function ExternalAttendanceRecon({ api, open, onClose }: {
  api: ExternalAttendanceApi; open: boolean; onClose: () => void;
}) {
  const [batches, setBatches] = useState<ImportBatch[]>([]);
  const [batchId, setBatchId] = useState<number | null>(null);
  const [recon, setRecon] = useState<Recon | null>(null);
  const [tab, setTab] = useState<ReconTab>('다른 칸');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    if (!open) return;
    let live = true;
    setError(null);
    api.importApi.batches()
      .then((b) => {
        if (!live) return;
        const applied = b.filter((x) => x.status === 'APPLIED');
        setBatches(applied);
        setBatchId((cur) => (cur !== null && applied.some((x) => x.batchId === cur) ? cur : applied[0]?.batchId ?? null));
      })
      .catch((e: unknown) => { if (live) setError(errText(e, '가져오기 묶음을 불러오지 못했어요')); });
    return () => { live = false; };
  }, [api, open]);

  useEffect(() => {
    if (!open || batchId === null) { setRecon(null); return; }
    let live = true;
    setBusy(true);
    setError(null);
    api.reconciliation(batchId)
      .then((r) => { if (live) setRecon(r); })
      .catch((e: unknown) => { if (live) { setRecon(null); setError(errText(e, '대조표를 만들지 못했어요')); } })
      .finally(() => { if (live) setBusy(false); });
    return () => { live = false; };
  }, [api, open, batchId, reload]);

  const exportFile = async () => {
    if (batchId === null) return;
    setBusy(true);
    try { saveFile(await api.exportReconciliation(batchId)); } catch (e) { setError(errText(e, '내려받지 못했어요')); } finally { setBusy(false); }
  };

  return (
    <Modal open={open} onClose={onClose} title="근무 집계 대조">
      <div className="ext-att-maps">
        <p className="muted sm">가져온 파일의 외부 계산값과 지금 Glass HR 근무 집계가 다른 날·항목만 보여 줘요. 집계를 다시 계산하면 바로 반영돼요. 원인은 추정이에요.</p>
        <div className="form__row">
          <label className="field"><span className="field__label">가져오기 묶음</span>
            <select className="input" aria-label="가져오기 묶음" value={batchId ?? ''} disabled={batches.length === 0}
              onChange={(e) => setBatchId(e.target.value ? Number(e.target.value) : null)}>
              {batches.length === 0 && <option value="">적용 중인 묶음이 없어요</option>}
              {batches.map((b) => <option key={b.batchId} value={b.batchId}>{at(b.createdAt)} · {b.fileName ?? `묶음 ${b.batchId}`} ({b.rowCount}행)</option>)}
            </select></label>
        </div>
        <Actions label="대조표 동작"
          primary={<button type="button" className="btn btn--primary" disabled={busy || batchId === null} onClick={() => void exportFile()}><LuDownload /> CSV 내려받기</button>}>
          <button type="button" className="btn btn--ghost" disabled={busy || batchId === null} onClick={() => setReload((n) => n + 1)}><LuRefreshCw /> 새로 고침</button>
        </Actions>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {recon && (
          <>
            <p className="sm" role="status">
              비교한 날 {recon.comparedDays}건 · <Badge tone={recon.diffs.length ? 'amber' : 'green'}>다른 칸 {recon.diffs.length}개</Badge>{' '}
              <Badge tone={recon.totals.length ? 'amber' : 'neutral'}>사원 {recon.totals.length}명</Badge>
            </p>
            <Segmented options={TABS} value={tab} onChange={setTab} small label="대조표 보기" />
            {recon.diffs.length === 0 ? <p className="muted sm">외부 값과 Glass HR 집계가 모두 같아요</p> : tab === '다른 칸' ? (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="다른 칸">
                  <thead><tr><th>사번</th><th>이름</th><th>날짜</th><th>항목</th><th>외부(분)</th><th>Glass HR(분)</th><th>차이(분)</th><th>추정 원인</th></tr></thead>
                  <tbody>
                    {recon.diffs.map((d) => (
                      <tr key={`${d.empId}-${d.date}-${d.item}`}>
                        <td data-label="사번" className="table__main">{d.empNo}</td>
                        <td data-label="이름">{d.name}</td>
                        <td data-label="날짜">{d.date}</td>
                        <td data-label="항목">{d.itemLabel}</td>
                        <td data-label="외부(분)">{d.externalMinutes}</td>
                        <td data-label="Glass HR(분)">{d.glassMinutes ?? '-'}</td>
                        <td data-label="차이(분)">{signed(d.diffMinutes)}</td>
                        <td data-label="추정 원인"><Badge tone={causeTone(d.cause)}>{d.causeLabel}</Badge></td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ) : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="사원별 합계">
                  <thead><tr><th>사번</th><th>이름</th><th>다른 날</th><th>합계 차이(외부 - Glass HR, 분)</th></tr></thead>
                  <tbody>
                    {recon.totals.map((t) => (
                      <tr key={t.empId}>
                        <td data-label="사번" className="table__main">{t.empNo}</td>
                        <td data-label="이름">{t.name}</td>
                        <td data-label="다른 날">{t.diffDays}일</td>
                        <td data-label="합계 차이">
                          {t.items.length === 0 ? '합계는 같아요' : t.items.map((s) => `${s.itemLabel} ${signed(s.diffMinutes)}`).join(' · ')}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </>
        )}
      </div>
    </Modal>
  );
}
