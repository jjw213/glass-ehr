import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Modal, MonthField, Segmented, won } from '../components/ui';
import {
  GAP_LABEL, ID_STATUS_LABEL, stmtPeriodLabel,
  type AckKind, type EarnerDiff, type SimplePayStmtApi, type StmtCheck, type StmtCreate, type StmtDetail, type StmtHeader,
  type StmtStatus, type StmtUnit,
} from '../api/simplePayStmt';
import { ymLabel } from '../api/withholdingReport';
import { formPrintApi, type FormPrintApi } from '../api/formPrint';
import { FormPrintPanel } from './FormPrintPanel';

/**
 * 급여관리 > 간이지급명세서 > 명세서 탭 (#556). 제출자·기간 목록 → 소득자별 명세(주민번호 원문 없이 식별정보 상태만) → 오류·차이 → 검증·마감.
 * 마감 후 원본이 바뀌면 알리고, 사유를 적어 재생성(새 버전)한다. 이전 본은 그대로 남는다. 제출 파일·공식 서식은 미확보라 만들지 않는다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const STATUS_LABEL: Record<StmtStatus, string> = { DRAFT: '초안', VERIFIED: '검증 완료', CLOSED: '마감' };
const STATUS_TONE: Record<StmtStatus, 'neutral' | 'blue' | 'green'> = { DRAFT: 'neutral', VERIFIED: 'blue', CLOSED: 'green' };
const LEVEL: Record<StmtCheck['level'], { tone: 'red' | 'amber' | 'blue'; text: string }> = {
  ERROR: { tone: 'red', text: '오류' }, REVIEW: { tone: 'amber', text: '보류' }, WARN: { tone: 'blue', text: '안내' },
};
const DIFF_LABEL: Record<EarnerDiff['kind'], string> = { ADDED: '추가', REMOVED: '제외', CHANGED: '변경' };
const signed = (n: number) => (n > 0 ? `+${won(n)}` : won(n));
const who = (no: string | null, name: string | null) => `${name ?? '—'}${no ? ` (${no})` : ''}`;

export function StatementsTab({ api, toast, canWrite, canDelete, today }: {
  api: SimplePayStmtApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [period, setPeriod] = useState(today.slice(0, 7));
  const [units, setUnits] = useState<StmtUnit[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const [creating, setCreating] = useState<(StmtCreate & { revise: boolean }) | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    setUnits(null);
    api.units(period).then((u) => { if (alive) setUnits(u); }, (e) => { if (alive) setError(errText(e, '명세서 목록을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, period, reload]);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!creating) return;
    if (creating.revise && !creating.reason.trim()) { setFormError('재생성 사유를 입력해 주세요'); return; }
    setBusy(true);
    try {
      const d = await api.create(creating);
      toast(d.stmt.versionNo > 1 ? `명세서를 재생성했어요(${d.stmt.versionNo}번째 버전)` : '명세서 초안을 만들었어요');
      setCreating(null);
      setOpenId(d.stmt.stmtId);
    } catch (e) {
      setFormError(errText(e, '명세서를 만들지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const startCreate = (biz: string, p: string, revise: boolean) => {
    setFormError(null);
    setCreating({ submitterBizNo: biz, period: p, reason: '', revise });
  };

  if (openId != null) {
    return <StatementDetailView api={api} id={openId} toast={toast} canWrite={canWrite} canDelete={canDelete}
      onBack={() => { setOpenId(null); setReload((n) => n + 1); }}
      onRevise={(h) => { setOpenId(null); startCreate(h.submitterBizNo, ymLabel(h.periodFrom), true); }} />;
  }
  const changed = (units ?? []).filter((u) => u.changedAfterClose);
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        제출자(지급자 매핑)·대상 기간별로 근로소득(일용 제외) 지급 건을 모아요. 대상 기간(반기·월별)과 제출 기한은 기준값에서 정해요.
        연말까지 지급하지 않은 근로소득은 12월 지급으로 넣고, 다음 해 실제 지급 때 다시 넣지 않아요. 여기 명세서는 내부 검토용이에요.
      </p>
      <div className="form__row">
        <label className="field"><span className="field__label">지급월</span>
          <MonthField value={period} onChange={(v) => v && setPeriod(v)} aria-label="지급월" /></label>
      </div>
      <Actions>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {changed.length > 0 && (
        <ul className="notice-list" aria-label="재생성이 필요한 명세서">
          {changed.map((u) => (
            <li key={u.submitterBizNo}><Badge tone="amber">원본 변경</Badge> {u.submitterName ?? u.submitterBizNo} {stmtPeriodLabel(u)} — 마감 후 지급 건이 바뀌었어요. 재생성해 주세요.</li>
          ))}
        </ul>
      )}
      {!units && !error && <p className="muted">불러오는 중…</p>}
      {units && (units.length === 0 ? <p className="muted code-empty">이 기간에 지급 건이나 제출자가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="제출자·기간 목록">
            <thead><tr><th>제출자</th><th>대상 기간</th><th>제출 기한</th><th>지급 건</th><th>지급액</th><th>명세서</th><th /></tr></thead>
            <tbody>
              {units.map((u) => (
                <tr key={u.submitterBizNo}>
                  <td className="table__main">{u.submitterName ?? '매핑 없음'} <span className="muted sm">{u.submitterBizNo}</span></td>
                  <td data-label="대상 기간">{stmtPeriodLabel(u)}</td>
                  <td data-label="제출 기한">{u.deadline ?? '기준값 없음'}</td>
                  <td data-label="지급 건" className="num">{u.liveCount}건</td>
                  <td data-label="지급액" className="num">{won(u.liveGross)}</td>
                  <td data-label="명세서">
                    {u.latest ? <>{u.latest.versionNo}번째 <Badge tone={STATUS_TONE[u.latest.status]}>{STATUS_LABEL[u.latest.status]}</Badge></> : <span className="muted">없음</span>}
                    {u.changedAfterClose && <Badge tone="amber">원본 변경</Badge>}
                  </td>
                  <td className="btn-row code-table__actions">
                    {u.latest && <button type="button" className="glass pill" onClick={() => setOpenId(u.latest!.stmtId)}>열기</button>}
                    {canWrite && !u.latest && u.submitterName && (
                      <button type="button" className="btn btn--primary" disabled={busy} onClick={() => startCreate(u.submitterBizNo, period, false)}><LuPlus /> 작성</button>
                    )}
                    {canWrite && u.latest?.status === 'CLOSED' && (
                      <button type="button" className="glass pill" disabled={busy} onClick={() => startCreate(u.submitterBizNo, period, true)}>재생성</button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={creating !== null} onClose={() => setCreating(null)} title={creating?.revise ? '명세서 재생성' : '명세서 작성'}>
        {creating && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="명세서 작성">
            <p className="sm">제출자 {creating.submitterBizNo} · 지급월 {creating.period}이 든 대상 기간</p>
            {creating.revise && (
              <label className="field"><span className="field__label">재생성 사유</span>
                <input className="input" maxLength={500} value={creating.reason} onChange={(e) => setCreating({ ...creating, reason: e.target.value })} /></label>
            )}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>만들기</button>
            </div>
          </form>
        )}
      </Modal>
    </div>
  );
}

const DETAIL_TABS = ['소득자별 명세', '오류·차이', '지급 건', '이력', '출력'] as const;
const SPS_FORMS = formPrintApi('SPS');
type DetailTab = typeof DETAIL_TABS[number];
type AckTarget = { diffKind: AckKind; runId: number; empId: number; label: string };

function DiffTable({ rows, label }: { rows: EarnerDiff[]; label: string }) {
  return (
    <div className="table-wrap">
      <table className="code-table table--scroll" aria-label={label}>
        <thead><tr><th>구분</th><th>사번</th><th>이름</th><th>이전 지급액</th><th>지금 지급액</th><th>지급액 차이</th><th>비과세 차이</th><th>과세 차이</th></tr></thead>
        <tbody>
          {rows.map((r) => (
            <tr key={`${r.kind}-${r.empId}`}>
              <td><Badge tone={r.kind === 'REMOVED' ? 'red' : r.kind === 'ADDED' ? 'green' : 'amber'}>{DIFF_LABEL[r.kind]}</Badge></td>
              <td>{r.empNo ?? '—'}</td><td className="table__main">{r.empName ?? '—'}</td>
              <td className="num">{won(r.beforeGross)}</td><td className="num">{won(r.afterGross)}</td>
              <td className="num">{signed(r.grossDiff)}</td><td className="num">{signed(r.nontaxDiff)}</td><td className="num">{signed(r.taxableDiff)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function StatementDetailView({ api, id, toast, canWrite, canDelete, onBack, onRevise, formApi = SPS_FORMS }: {
  api: SimplePayStmtApi; id: number; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; onBack: () => void;
  onRevise: (h: StmtHeader) => void; formApi?: FormPrintApi;
}) {
  const [d, setD] = useState<StmtDetail | null>(null);
  const [history, setHistory] = useState<StmtHeader[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<DetailTab>('소득자별 명세');
  const [busy, setBusy] = useState(false);
  const [ack, setAck] = useState<(AckTarget & { reason: string }) | null>(null);
  const [ackError, setAckError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    Promise.all([api.detail(id), api.history(id)]).then(([r, hs]) => { if (alive) { setD(r); setHistory(hs); setError(null); } },
      (e) => { if (alive) setError(errText(e, '명세서를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, id, reload]);

  const run = async (f: (lockNo: number) => Promise<StmtDetail>, done: (r: StmtDetail) => string) => {
    if (!d) return;
    setBusy(true);
    try {
      const r = await f(d.stmt.lockNo);
      setD(r);
      toast(done(r));
    } catch (e) {
      toast(errText(e, '처리하지 못했어요'));
      setReload((n) => n + 1);
    } finally {
      setBusy(false);
    }
  };
  const submitAck = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!ack || !d) return;
    if (!ack.reason.trim()) { setAckError('확인 사유를 입력해 주세요'); return; }
    setBusy(true);
    try {
      setD(await api.addAck(id, d.stmt.lockNo, { diffKind: ack.diffKind, runId: ack.runId, empId: ack.empId, reason: ack.reason }));
      toast('확인 사유를 남겼어요. 다시 검증해 주세요');
      setAck(null);
    } catch (e) {
      setAckError(errText(e, '확인 사유를 남기지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  if (error) return <div className="section-stack"><Actions><button type="button" className="glass pill" onClick={onBack}>목록</button></Actions><p className="badge badge--red" role="alert">{error}</p></div>;
  if (!d) return <p className="muted">불러오는 중…</p>;
  const h = d.stmt;
  const closed = h.status === 'CLOSED';
  const editable = canWrite && !closed;
  const openAck = (t: AckTarget) => { setAckError(null); setAck({ ...t, reason: '' }); };
  const ackable = (c: StmtCheck) => c.code === 'DUPLICATE' && c.runId != null && c.empId != null;
  return (
    <div className="section-stack">
      <Actions primary={editable && (
        h.status === 'VERIFIED'
          ? <button type="button" className="btn btn--primary" disabled={busy}
            onClick={() => void run((l) => api.close(id, l), () => '명세서를 마감했어요')}>마감</button>
          : <button type="button" className="btn btn--primary" disabled={busy}
            onClick={() => void run((l) => api.verify(id, l), (x) => (x.stmt.status === 'VERIFIED' ? '검증을 마쳤어요' : '막는 항목이 있어 검증을 마치지 못했어요'))}>검증</button>
      )}>
        <button type="button" className="glass pill" onClick={onBack}>목록</button>
        {editable && <button type="button" className="glass pill" disabled={busy}
          onClick={() => void run((l) => api.refresh(id, l), () => '지급 건을 다시 읽었어요')}>다시 읽기</button>}
        {canWrite && closed && d.latest && <button type="button" className="glass pill" onClick={() => onRevise(h)}>재생성</button>}
      </Actions>
      <p className="badge badge--red" role="status">내부 검토용 · 제출 파일 미확보 · 공식 서식은 '출력' 탭</p>
      <dl className="kv" aria-label="명세서 정보">
        <div><dt>제출자</dt><dd>{d.submitterName ?? '—'} ({h.submitterBizNo})</dd></div>
        <div><dt>대상 기간</dt><dd>근로소득(일용 제외) {stmtPeriodLabel(h)}</dd></div>
        <div><dt>버전·상태</dt><dd>{h.versionNo}번째 <Badge tone={STATUS_TONE[h.status]}>{STATUS_LABEL[h.status]}</Badge>{!d.latest && <span className="muted sm"> (이전 본)</span>}</dd></div>
        <div><dt>제출 기한</dt><dd>{d.deadline ?? '기준값 없음'}</dd></div>
        <div><dt>작성</dt><dd>{h.createdBy}{h.verifiedBy && ` · 검증 ${h.verifiedBy}`}{h.closedBy && ` · 마감 ${h.closedBy}`}</dd></div>
        {h.parentId != null && <div><dt>재생성 사유</dt><dd>{h.reason} {h.diffNote && <span className="muted sm">(이전 본 대비 {h.diffNote})</span>}</dd></div>}
      </dl>
      {d.changedAfterClose && (
        <ul className="notice-list" aria-label="마감 후 변경">
          <li><Badge tone="amber">원본 변경</Badge> 마감 후 지급 건이 바뀌었어요. 이 본은 그대로 두고 '재생성'으로 새 버전을 만들어 주세요.</li>
        </ul>
      )}
      {d.checks.length > 0 && (
        <ul className="notice-list" aria-label="검증 결과">
          {d.checks.map((c, i) => (
            <li key={`${c.code}-${i}`}>
              <Badge tone={LEVEL[c.level].tone}>{LEVEL[c.level].text}</Badge> {c.message}
              {editable && ackable(c) && <> <button type="button" className="glass pill" disabled={busy}
                onClick={() => openAck({ diffKind: 'DUPLICATE', runId: c.runId!, empId: c.empId!, label: c.message })}>확인 사유</button></>}
            </li>
          ))}
        </ul>
      )}
      {!closed && d.closable && <p className="badge badge--green" role="status">막는 항목이 없어요</p>}
      <Segmented small scroll options={DETAIL_TABS} value={tab} onChange={setTab} label="명세서 보기" />
      {tab === '소득자별 명세' && (d.earners.length === 0 ? <p className="muted code-empty">소득자가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--scroll" aria-label="소득자별 명세">
            <thead><tr><th>사번</th><th>이름</th><th>식별정보</th><th>건수</th><th>지급액</th><th>비과세</th><th>과세</th></tr></thead>
            <tbody>
              {d.earners.map((e) => (
                <tr key={e.empId}>
                  <td>{e.empNo ?? '—'}</td><td className="table__main">{e.empName ?? '—'}</td>
                  <td><Badge tone={e.idStatus === 'OK' ? 'green' : 'red'}>{ID_STATUS_LABEL[e.idStatus]}</Badge></td>
                  <td className="num">{e.count}건{e.deemedCount > 0 && <span className="muted sm"> 의제 {e.deemedCount}</span>}</td>
                  <td className="num">{won(e.gross)}</td><td className="num">{won(e.nontax)}</td><td className="num">{won(e.taxable)}</td>
                </tr>
              ))}
              <tr>
                <td className="table__main"><b>합계</b></td><td>{d.total.empCount}명</td><td />
                <td className="num">{d.total.count}건{d.total.deemedCount > 0 && <span className="muted sm"> 의제 {d.total.deemedCount}</span>}</td>
                <td className="num">{won(d.total.gross)}</td><td className="num">{won(d.total.nontax)}</td><td className="num">{won(d.total.taxable)}</td>
              </tr>
            </tbody>
          </table>
        </div>
      ))}
      {tab === '오류·차이' && (
        <>
          <h3 className="sm">원천세 집계와 비교</h3>
          {d.gaps.length === 0 ? <p className="muted code-empty">원천세 신고서와 다른 지급 건이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--scroll" aria-label="원천세 차이">
                <thead><tr><th>구분</th><th>사번</th><th>이름</th><th>명세서 지급월</th><th>원천세 기간</th><th>명세서</th><th>원천세</th><th>차이</th><th>사유</th><th>확인</th></tr></thead>
                <tbody>
                  {d.gaps.map((g) => (
                    <tr key={`${g.kind}-${g.runId}-${g.empId}`}>
                      <td><Badge tone={!g.blocking ? 'blue' : g.ackReason ? 'neutral' : 'amber'}>{GAP_LABEL[g.kind]}</Badge></td>
                      <td>{g.empNo ?? '—'}</td><td className="table__main">{g.empName ?? '—'}</td>
                      <td>{g.stmtMonth ? ymLabel(g.stmtMonth) : '—'}</td><td>{g.whtPeriod ?? '—'}</td>
                      <td className="num">{won(g.stmtGross)}</td><td className="num">{won(g.whtGross)}</td><td className="num">{signed(g.amount)}</td>
                      <td className="sm">{g.reason}</td>
                      <td>
                        {g.ackReason ? <span className="sm">{g.ackReason}</span>
                          : g.blocking && editable ? <button type="button" className="glass pill" disabled={busy}
                            onClick={() => openAck({ diffKind: g.kind as AckKind, runId: g.runId, empId: g.empId, label: `${GAP_LABEL[g.kind]} · ${who(g.empNo, g.empName)}` })}>확인 사유</button>
                            : g.blocking ? <Badge tone="amber">미해결</Badge> : '—'}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {d.linked.length > 0 && (
            <>
              <h3 className="sm">이전 기간에 지급 의제로 넣은 건(다시 넣지 않음)</h3>
              <ul className="notice-list" aria-label="지급 의제 연결">
                {d.linked.map((l) => (
                  <li key={`${l.runId}-${l.empId}`}><Badge tone="blue">의제 연결</Badge> {who(l.empNo, l.empName)} 귀속 {ymLabel(l.payMonth)} · 실제 지급 {l.paidDate ?? '—'} → {ymLabel(l.stmtMonth)} 명세서에 포함 ({won(l.gross)})</li>
                ))}
              </ul>
            </>
          )}
          {d.acks.length > 0 && (
            <>
              <h3 className="sm">남긴 확인 사유</h3>
              <ul className="notice-list" aria-label="확인 사유">
                {d.acks.map((a) => (
                  <li key={a.ackId}>
                    <Badge tone="neutral">{a.diffKind === 'DUPLICATE' ? '중복 지급' : GAP_LABEL[a.diffKind]}</Badge> 차수 #{a.runId} · {a.reason} <span className="muted sm">{a.createdBy}</span>
                    {canDelete && !closed && <> <button type="button" className="glass pill" disabled={busy}
                      onClick={() => void run((l) => api.deleteAck(id, a.ackId, l), () => '확인 사유를 지웠어요. 다시 검증해 주세요')}>삭제</button></>}
                  </li>
                ))}
              </ul>
            </>
          )}
          {d.liveDiffs.length > 0 && <><h3 className="sm">마감 후 바뀐 소득자</h3><DiffTable rows={d.liveDiffs} label="마감 후 변경 소득자" /></>}
        </>
      )}
      {tab === '지급 건' && (d.sources.length === 0 ? <p className="muted code-empty">지급 건이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--scroll" aria-label="지급 건">
            <thead><tr><th>사번</th><th>이름</th><th>차수</th><th>귀속월</th><th>실제 지급일</th><th>명세서 지급월</th><th>지급액</th><th>비과세</th><th>과세</th></tr></thead>
            <tbody>
              {d.sources.map((s) => (
                <tr key={`${s.runId}-${s.empId}`}>
                  <td>{s.empNo ?? '—'}</td><td className="table__main">{s.empName ?? '—'}</td>
                  <td>#{s.runId} <span className="muted sm">확정 {s.confirmNo}차</span></td>
                  <td>{ymLabel(s.payMonth)}</td><td>{s.paidDate ?? '미지급'}</td>
                  <td>{ymLabel(s.stmtMonth)}{s.deemed && <Badge tone="blue">12월 지급 의제</Badge>}</td>
                  <td className="num">{won(s.gross)}</td><td className="num">{won(s.nontax)}</td><td className="num">{won(s.taxable)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      {tab === '이력' && (
        <>
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="재생성 이력">
              <thead><tr><th>버전</th><th>상태</th><th>사유</th><th>이전 본 대비</th><th>작성·마감</th></tr></thead>
              <tbody>
                {history.map((x) => (
                  <tr key={x.stmtId}>
                    <td className="table__main">{x.versionNo}번째{x.stmtId === h.stmtId && <span className="muted sm"> (지금 보는 본)</span>}</td>
                    <td data-label="상태"><Badge tone={STATUS_TONE[x.status]}>{STATUS_LABEL[x.status]}</Badge></td>
                    <td data-label="사유">{x.reason ?? '—'}</td>
                    <td data-label="이전 본 대비" className="sm">{x.diffNote ?? '—'}</td>
                    <td data-label="작성·마감" className="sm">{x.createdBy}{x.closedBy && ` · 마감 ${x.closedBy}`}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {d.parentDiffs.length > 0 && <><h3 className="sm">이전 본 대비 소득자 차이</h3><DiffTable rows={d.parentDiffs} label="이전 본 대비 차이" /></>}
        </>
      )}
      {tab === '출력' && <FormPrintPanel api={formApi} id={id} closed={closed} canWrite={canWrite} canDelete={canDelete} toast={toast} />}
      <Modal open={ack !== null} onClose={() => setAck(null)} title="확인 사유 남기기">
        {ack && (
          <form className="form" onSubmit={(e) => void submitAck(e)} noValidate aria-label="확인 사유">
            <p className="sm">{ack.label}</p>
            <label className="field"><span className="field__label">확인 사유</span>
              <input className="input" maxLength={500} value={ack.reason} onChange={(e) => setAck({ ...ack, reason: e.target.value })} /></label>
            {ackError && <p className="badge badge--red" role="alert">{ackError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>
    </div>
  );
}
