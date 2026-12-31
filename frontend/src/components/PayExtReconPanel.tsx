import { useEffect, useState } from 'react';
import { LuDownload, LuRefreshCw, LuUpload } from 'react-icons/lu';
import { INSURANCE_LABEL } from '../api/payEmpInfo';
import { CALC_MODE_LABEL, type CalcMode } from '../api/payRuns';
import { Actions, Badge, Segmented, ToggleLine } from './ui';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import {
  isDifferent, SIDE_LABEL, STATUS_LABEL,
  type InstallmentDecision, type ExtBatch, type ExtItemMap, type ExtPreview, type ExtRecon, type ExtTarget, type PayExtResultApi, type ReconCell,
} from '../api/payExtResults';

/**
 * 급여 차수 › 외부 대조 탭(#423, 설계 6.1~6.3). 기존 급여시스템 결과(가로형 CSV: 사번 + 항목 열)를 올려 우리 계산과 대조한다.
 * 묶음을 명시적으로 적용할 때만 대장을 바꾼다. 매핑 안 된 항목이 있으면 저장하지 못한다. 허용 오차(회사 설정, 기본 0원) 안의 차이는 '허용'으로
 * 표시하고 숨기지 않는다. 금액을 콘솔·오류 문구에 남기지 않는다. 내려받기 기록은 서버가 남긴다.
 */
const SUB_TABS = ['대조표', '항목 매핑', '가져온 기록'] as const;
type SubTab = typeof SUB_TABS[number];
const won = (n: number | null) => (n == null ? '—' : n.toLocaleString('ko-KR'));
const signed = (n: number) => (n === 0 ? '0' : `${n > 0 ? '+' : ''}${won(n)}`);
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const at = (s: string) => s.replace('T', ' ').slice(0, 16);
const IGNORE = '__IGNORE__';

function statusBadge(c: Pick<ReconCell, 'status' | 'side'>) {
  return (
    <>
      <Badge tone={c.status === 'DIFF' ? 'red' : c.status === 'ALLOWED' ? 'amber' : undefined}>{STATUS_LABEL[c.status]}</Badge>
      {c.side !== 'BOTH' && <> <Badge tone="blue">{SIDE_LABEL[c.side]}</Badge></>}
    </>
  );
}

export function PayExtReconPanel({ api, runId, canWrite, toast, mode = 'INTERNAL', onApply, save = saveFile }: {
  mode?: CalcMode; onApply?: (mode: CalcMode, batchId: number | null, decisions: InstallmentDecision[]) => Promise<void>;
  api: PayExtResultApi; runId: number; canWrite: boolean; toast: (text: string) => void;
  /** 파일 저장(테스트에서 바꿔 끼운다). */
  save?: (f: DownloadedFile) => void;
}) {
  const [choice, setChoice] = useState<CalcMode>(mode);
  const [tab, setTab] = useState<SubTab>('대조표');
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<ExtPreview | null>(null);
  const [recon, setRecon] = useState<ExtRecon | null>(null);
  const [answers, setAnswers] = useState<Record<number, string>>({});
  const [batches, setBatches] = useState<ExtBatch[]>([]);
  const [batchId, setBatchId] = useState<number | undefined>(undefined);
  const [maps, setMaps] = useState<ExtItemMap[]>([]);
  const [targets, setTargets] = useState<ExtTarget[]>([]);
  const [diffOnly, setDiffOnly] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);
  const [draft, setDraft] = useState<{ extCode: string; target: string }>({ extCode: '', target: '' });

  useEffect(() => { setBatchId(undefined); setPreview(null); setFile(null); }, [runId]);

  useEffect(() => {
    let alive = true;
    setError(null);
    Promise.all([api.recon(runId, batchId), api.batches(runId), api.maps(), api.targets()]).then(([r, b, m, t]) => {
      if (!alive) return;
      setAnswers({}); setRecon(r); setBatches(b); setMaps(m); setTargets(t);
    }, (e) => { if (alive) { setRecon(null); setError(errText(e, '외부 대조를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, runId, batchId, reload]);

  const run = async (fn: () => Promise<void>, fallback: string) => {
    setBusy(true);
    setError(null);
    try { await fn(); } catch (e) { setError(errText(e, fallback)); } finally { setBusy(false); }
  };

  const check = (f: File) => run(async () => setPreview(await api.preview(runId, f)), '파일을 확인하지 못했어요');
  const pick = (f: File | null) => { setFile(f); setPreview(null); if (f) void check(f); };
  const uploadFile = () => run(async () => {
    if (!file) return;
    const saved = await api.upload(runId, file);
    toast('외부 결과를 새 묶음으로 저장했어요');
    setFile(null); setPreview(null); setRecon(null); setBatchId(saved.batchId); setTab('대조표'); setReload((n) => n + 1);
  }, '외부 결과를 저장하지 못했어요');

  const saveMap = (extCode: string, target: string) => run(async () => {
    const code = extCode.trim();
    if (!code) throw new Error('외부 항목 이름을 적어 주세요');
    if (!target) throw new Error('우리 급여항목을 고르거나 무시를 골라 주세요');
    setMaps(await api.saveMap({ extCode: code, itemCode: target === IGNORE ? null : target, ignore: target === IGNORE }));
    setDraft({ extCode: '', target: '' });
    toast('매핑을 저장했어요');
    if (file) setPreview(await api.preview(runId, file));
  }, '매핑을 저장하지 못했어요');

  const removeMap = (extCode: string) => run(async () => { setMaps(await api.removeMap(extCode)); toast('매핑을 지웠어요'); },
    '매핑을 지우지 못했어요');

  const exportCsv = () => run(async () => {
    save(await api.exportRecon(runId, batchId, diffOnly));
    toast('대조표를 내려받았어요');
  }, '대조표를 내려받지 못했어요');

  const targetName = (code: string | null) => targets.find((t) => t.itemCode === code)?.itemName ?? code ?? '';
  const currentLabel = mode === 'EXTERNAL' ? '반영된 대장' : '우리 계산';
  const r = recon;
  const installments = choice === 'EXTERNAL' ? r?.installments ?? [] : [];
  const employees = new Map(r?.emps.map((e) => [e.empId, e]));
  const decisions = installments.flatMap(({ sourceId, installmentNo, amount }) =>
    answers[sourceId] ? [{ sourceId, installmentNo, amount, included: answers[sourceId] === 'yes' }] : []);
  const cells = r ? r.cells.filter((c) => !diffOnly || isDifferent(c)) : [];

  return (
    <div className="section-stack">
      {canWrite && (
        <div className="btn-row" role="group" aria-label="외부 결과 올리기">
          <input type="file" accept=".csv,text/csv" aria-label="외부 결과 파일" className="input"
            onChange={(e) => pick(e.target.files?.[0] ?? null)} />
          <Actions primary={
            <button type="button" className="btn btn--primary" disabled={busy || !preview?.confirmable} onClick={() => void uploadFile()}>
              <LuUpload aria-hidden /> 저장
            </button>
          } />
        </div>
      )}
      {canWrite && <p className="muted sm" role="note">엑셀에서 CSV 로 저장한 파일. 첫 줄에 '사번'과 항목 열(사원 한 줄). '이름'·'성명' 열은 읽지 않고, 빈 칸은 값 없음으로 봐요. 외부 사번은 외부 근태 가져오기의 사번 매핑을 함께 써요.</p>}
      {canWrite && <p className="muted sm">외부 확정용 CSV에는 지급합계, 공제합계, 실지급액 열이 필요해요. 계산방법, 근로일수, 근로분, 연장분, 야간분, 휴일분도 넣어 주세요. 이 열은 매핑 없이 읽으며 기재사항이 빠지면 명세서 공개 전에 알려 드려요.</p>}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {preview && (
        <div className="section-stack" aria-label="파일 확인 결과">
          <p className="muted sm">사원 {preview.empCount}명 · 항목 열 {preview.columns.length}개{preview.errorCount > 0 ? ` · 오류 ${preview.errorCount}건` : ''}</p>
          {preview.unmapped.length > 0 && (
            <div className="section-stack">
              <p><Badge tone="red">저장 불가</Badge> 매핑 안 된 외부 항목이 있어요. 매핑하면 다시 확인해요.</p>
              <ul className="section-stack" aria-label="매핑 안 된 항목">
                {preview.unmapped.map((ext) => (
                  <li key={ext} className="btn-row">
                    <span>{ext}</span>
                    <select className="input" aria-label={`${ext} 매핑`} defaultValue="" disabled={busy}
                      onChange={(e) => { if (e.target.value) void saveMap(ext, e.target.value); }}>
                      <option value="">우리 항목 고르기</option>
                      {targets.map((t) => <option key={t.itemCode} value={t.itemCode}>{t.itemName} ({t.kind === 'PAY' ? '지급' : '공제'})</option>)}
                      <option value={IGNORE}>무시(대조하지 않음)</option>
                    </select>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {preview.errors.length > 0 && (
            <ul className="notice-list" aria-label="행 오류">
              {preview.errors.map((e, i) => <li key={`${e.rowNo}-${i}`}><Badge tone="red">{e.rowNo}행</Badge> {e.message}</li>)}
            </ul>
          )}
          {preview.confirmable && <p className="muted sm">저장할 수 있어요. 다시 올리면 새 묶음으로 남고, 대조는 가장 최근 묶음으로 해요.</p>}
        </div>
      )}

      <Segmented small options={SUB_TABS} value={tab} onChange={setTab} label="외부 대조 탭" />

      {tab === '대조표' && (
        <div className="section-stack">
          <div className="btn-row" role="group" aria-label="대조표 필터와 동작">
            <select className="input" aria-label="묶음" value={batchId ?? ''} onChange={(e) => { setRecon(null); setBatchId(e.target.value ? Number(e.target.value) : undefined); }}>
              <option value="">가장 최근 묶음</option>
              {batches.map((b) => <option key={b.batchId} value={b.batchId}>{at(b.createdAt)} {b.fileName ?? ''}</option>)}
            </select>
            <ToggleLine checked={diffOnly} onChange={setDiffOnly} label="차이 있는 것만 보기" />
            <Actions queryPrimary primary={
              <button type="button" className="btn btn--primary" disabled={busy || !r?.batch} onClick={() => void exportCsv()}>
                <LuDownload aria-hidden /> 엑셀 내려받기
              </button>
            }>
              <button type="button" className="glass pill" disabled={busy} onClick={() => setReload((n) => n + 1)}>
                <LuRefreshCw aria-hidden /> 새로 고침
              </button>
            </Actions>
          </div>
          {onApply && (
            <div className="section-stack">
              <div className="btn-row">
                <label className="field"><span className="field__label">계산 방식</span>
                  <select className="input" value={choice} onChange={(e) => setChoice(e.target.value as CalcMode)}>
                    <option value="INTERNAL">{CALC_MODE_LABEL.INTERNAL}</option>
                    <option value="EXTERNAL">{CALC_MODE_LABEL.EXTERNAL}</option>
                  </select>
                </label>
              </div>
              {installments.length > 0 && <>
                <p className="muted sm">이달 정산 금액이 외부 결과에 포함됐는지 회차별로 선택하세요. 미포함 회차는 미정산으로 남고, 이후 회차를 반영하려면 먼저 정산해야 해요.</p>
                <div className="table-wrap">
                  <table className="code-table table--cards" aria-label="외부 보험 정산 회차">
                    <thead><tr><th>사원</th><th>원본번호</th><th>보험 · 부담</th><th>회차</th><th>정산 금액</th><th>외부 결과 포함 여부</th></tr></thead>
                    <tbody>{installments.map((i) => {
                      const emp = employees.get(i.empId);
                      const label = INSURANCE_LABEL[i.insurance] + (i.payer === 'EMPLOYEE' ? ' 근로자' : ' 사업주');
                      return <tr key={i.sourceId}>
                        <td className="table__main nowrap">{emp?.empName} ({emp?.empNo})</td>
                        <td data-label="원본번호">{i.referenceNo}</td>
                        <td data-label="보험 · 부담">{label}</td>
                        <td data-label="회차">{i.installmentNo}회</td>
                        <td className="num" data-label="정산 금액">{won(i.amount)}원</td>
                        <td data-label="외부 결과"><select className="input" disabled={busy}
                          aria-label={`${emp?.empNo} ${i.referenceNo} ${label} ${i.installmentNo}회 포함 여부`}
                          value={answers[i.sourceId] ?? ''} onChange={(e) => setAnswers({ ...answers, [i.sourceId]: e.target.value })}>
                          <option value="">선택</option><option value="yes">포함</option><option value="no">미포함</option>
                        </select></td>
                      </tr>;
                    })}</tbody>
                  </table>
                </div>
              </>}
              <div className="btn-row">
                <Actions primary={<button type="button" className="btn btn--primary"
                  disabled={busy || decisions.length !== installments.length || (choice === 'EXTERNAL' ? !r?.batch || (batchId != null && r.batch.batchId !== batchId) : mode === choice)}
                  onClick={() => void run(() => onApply(choice, choice === 'EXTERNAL' ? r?.batch?.batchId ?? null : null, decisions), '방식을 바꾸지 못했어요')}>
                  {choice === 'EXTERNAL' ? '선택한 묶음 반영' : '우리 계산으로 변경'}
                </button>} />
              </div>
              {(choice !== mode || choice === 'EXTERNAL') && <p className="muted sm">기존 계산 결과를 지워요. {choice === 'EXTERNAL' ? '선택한 묶음을 반영한 뒤 급여대장에서 확인하고 확정하세요.' : '변경 후 다시 계산하세요.'}</p>}
            </div>
          )}
          {!r ? (!error && <p className="muted code-empty">불러오는 중이에요…</p>) : !r.batch ? (
            <p className="muted code-empty">이 차수에 올린 외부 결과가 없어요</p>
          ) : (
            <>
              <p className="muted sm" role="note">
                {`묶음: ${at(r.batch.createdAt)} ${r.batch.createdBy} · ${r.batch.fileName ?? ''} · 허용 오차 ${won(r.tolerance)}원(회사 설정)`}
                {!r.calculated && mode === 'INTERNAL' && ' · 우리 계산 결과가 없어요. 먼저 계산하면 대조할 수 있어요.'}
              </p>
              <div className="btn-row" aria-label="대조 요약">
                <Badge tone={r.summary.diffCount > 0 ? 'red' : 'green'}>차이 {r.summary.diffCount}칸</Badge>
                <Badge tone={r.summary.allowedCount > 0 ? 'amber' : undefined}>허용 {r.summary.allowedCount}칸</Badge>
                <Badge tone={r.summary.extOnlyEmps > 0 ? 'blue' : undefined}>외부에만 있는 사원 {r.summary.extOnlyEmps}명</Badge>
                <Badge tone={r.summary.oursOnlyEmps > 0 ? 'blue' : undefined}>{currentLabel}에만 있는 사원 {r.summary.oursOnlyEmps}명</Badge>
              </div>
              {r.emps.some((e) => e.side !== 'BOTH') && (
                <ul className="notice-list" aria-label="한쪽에만 있는 사원">
                  {r.emps.filter((e) => e.side !== 'BOTH').map((e) => (
                    <li key={e.empId}><Badge tone="blue">{SIDE_LABEL[e.side]}</Badge> {e.empName} <span className="muted sm">{e.empNo}</span></li>
                  ))}
                </ul>
              )}
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="항목별 차이 합계">
                  <thead><tr><th>항목</th><th className="num">외부</th><th className="num">{currentLabel}</th><th className="num">차이</th><th className="num">차이 칸</th></tr></thead>
                  <tbody>
                    {r.items.map((t) => (
                      <tr key={t.itemCode}>
                        <td className="table__main">{t.itemName} <span className="muted sm">{t.kind === 'PAY' ? '지급' : t.kind === 'DEDUCT' ? '공제' : ''}</span></td>
                        <td className="num" data-label="외부">{won(t.ext)}</td>
                        <td className="num" data-label={currentLabel}>{won(t.ours)}</td>
                        <td className="num" data-label="차이">{signed(t.diff)}</td>
                        <td className="num" data-label="차이 칸">{t.diffCount}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              {cells.length === 0 ? <p className="muted code-empty">{diffOnly ? '차이 나는 칸이 없어요' : '대조할 칸이 없어요'}</p> : (
                <div className="table-wrap">
                  <table className="code-table table--cards" aria-label="사원·항목별 대조">
                    <thead><tr><th>사원</th><th>항목</th><th className="num">외부</th><th className="num">{currentLabel}</th><th className="num">차이</th><th>판정</th></tr></thead>
                    <tbody>
                      {cells.map((c) => (
                        <tr key={`${c.empId}-${c.itemCode}`}>
                          <td className="table__main">{c.empName} <span className="muted sm">{c.empNo}</span></td>
                          <td data-label="항목">{c.itemName}</td>
                          <td className="num" data-label="외부">{won(c.ext)}</td>
                          <td className="num" data-label={currentLabel}>{won(c.ours)}</td>
                          <td className="num" data-label="차이">{signed(c.diff)}</td>
                          <td data-label="판정">{statusBadge(c)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </>
          )}
        </div>
      )}

      {tab === '항목 매핑' && (
        <div className="section-stack">
          <p className="muted sm" role="note">법인 공통 매핑이에요. 여러 외부 항목을 같은 우리 항목에 매핑하면 합쳐서 대조해요. 무시한 항목은 대조하지 않아요.</p>
          {canWrite && (
            <div className="btn-row" role="group" aria-label="매핑 추가">
              <input className="input" aria-label="외부 항목 이름" placeholder="외부 항목(파일의 열 이름)" value={draft.extCode}
                maxLength={100} onChange={(e) => setDraft({ ...draft, extCode: e.target.value })} />
              <select className="input" aria-label="우리 급여항목" value={draft.target} onChange={(e) => setDraft({ ...draft, target: e.target.value })}>
                <option value="">우리 항목 고르기</option>
                {targets.map((t) => <option key={t.itemCode} value={t.itemCode}>{t.itemName} ({t.kind === 'PAY' ? '지급' : '공제'})</option>)}
                <option value={IGNORE}>무시(대조하지 않음)</option>
              </select>
              <Actions primary={
                <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void saveMap(draft.extCode, draft.target)}>매핑 저장</button>
              } />
            </div>
          )}
          {maps.length === 0 ? <p className="muted code-empty">등록한 매핑이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="항목 매핑">
                <thead><tr><th>외부 항목</th><th>우리 급여항목</th><th>바꾼 사람</th>{canWrite && <th />}</tr></thead>
                <tbody>
                  {maps.map((m) => (
                    <tr key={m.extCode}>
                      <td className="table__main">{m.extCode}</td>
                      <td data-label="우리 급여항목">{m.ignore ? <Badge>무시</Badge> : targetName(m.itemCode)}</td>
                      <td data-label="바꾼 사람">{m.updatedBy} <span className="muted sm">{at(m.updatedAt)}</span></td>
                      {canWrite && (
                        <td><Actions><button type="button" className="glass pill" disabled={busy} onClick={() => void removeMap(m.extCode)}>지우기</button></Actions></td>
                      )}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {tab === '가져온 기록' && (batches.length === 0 ? <p className="muted code-empty">올린 외부 결과가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="가져온 기록">
            <thead><tr><th>올린 시각</th><th>파일</th><th className="num">사원</th><th>올린 사람</th></tr></thead>
            <tbody>
              {batches.map((b, i) => (
                <tr key={b.batchId}>
                  <td className="table__main">{at(b.createdAt)} {i === 0 && <Badge tone="green">최근</Badge>}</td>
                  <td data-label="파일">{b.fileName ?? '—'}</td>
                  <td className="num" data-label="사원">{b.empCount}명</td>
                  <td data-label="올린 사람">{b.createdBy}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
    </div>
  );
}
