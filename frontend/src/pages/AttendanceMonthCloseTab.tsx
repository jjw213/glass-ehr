import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal, Toggle, cx } from '../components/ui';
import {
  ATTENDANCE_MONTH, CHECK_KIND_LABEL, CORRECTION_STATUS_LABEL, DAY_MAX, PAYROLL_EXPORT_UNIT_LABEL, REASON_MAX, RESOLUTION_LABEL, minutesText, recentMonths, validateSchedule,
  type AttendanceCloseApi, type CloseView, type Confirmed, type CorrectionRow, type CorrectionStatus, type PayrollExportUnit, type PeriodDetail, type ScheduleView,
} from '../api/attendanceClose';
import { saveFile as defaultSaveFile, type DownloadedFile } from '../api/employeeImport';
import { STAGE_LABEL } from '../api/payrollInputs';
import { canAdvanceAttendanceClose, canRevertAttendanceClose } from '../nav';

/**
 * 근태관리 > 근태 마감 > 월 마감 탭 (#301). 서버 동작은 그대로 쓰고 화면만 만든다.
 * - 진행(advance)·일정 저장·수정 요청 처리는 ATTENDANCE_CLOSE, 되돌리기는 ATTENDANCE_CLOSE_REVERT 만 버튼이 보인다(서버가 다시 막는다).
 * - 마감 거부(409)는 문구만 오므로, 점검 목록(`/api/attendance/month-close/{월}`)을 다시 읽어 남은 항목을 표로 보여 준다.
 * - 마감된 달을 되돌리는 것은 같은 달 급여가 입력(INPUT) 단계일 때만 된다(서버 WorkPeriodService.revert 와 같은 기준).
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const stageText = (s: string) => STAGE_LABEL[s] ?? s;
const at = (t: string | null) => (t ? t.replace('T', ' ').slice(0, 16) : '—');
const lastChange = (p: PeriodDetail) => p.history.length ? p.history[p.history.length - 1] : null;

const ADVANCE_NOTICE: Record<string, string> = {
  REVIEW: '검토로 넘기면 직원이 이 달 근태 정정을 새로 신청할 수 없어요.',
  CLOSED: '마감하면 이 달 출퇴근·정정·연장근로 승인이 잠기고, 확정본이 급여 입력 원장으로 넘어가요.',
};
const CORRECTION_FILTERS: (CorrectionStatus | '')[] = ['APPROVED', 'PENDING', 'RESOLVED', 'REJECTED', 'WITHDRAWN', ''];

function StageLine({ p, label }: { p: PeriodDetail | null | 'error'; label: string }) {
  if (p === null) return <span className="muted sm">불러오는 중…</span>;
  if (p === 'error') return <span className="muted sm">확인할 수 없어요</span>;
  return (
    <span className="sm" aria-label={`${label} 단계`}>
      {p.stages.map((s, i) => (
        <span key={s}>
          {i > 0 && <span className="muted"> → </span>}
          {s === p.stage ? <Badge tone={p.locked ? 'green' : 'blue'}>{stageText(s)}</Badge> : <span className="muted">{stageText(s)}</span>}
        </span>
      ))}
    </span>
  );
}

interface MonthRow { month: string; attendance: PeriodDetail | 'error'; payroll: PeriodDetail | 'error' }

export function AttendanceMonthCloseTab({ api, toast, permissions, month, onMonth, today, onShowSummary, saveFile = defaultSaveFile }: {
  api: AttendanceCloseApi; toast: (text: string) => void; permissions: readonly string[];
  month: string; onMonth: (m: string) => void; today: string;
  /** 근무 집계 탭(#314)으로 같은 달을 골라 넘어간다. 그 탭 권한이 없으면 없다. */
  onShowSummary?: () => void;
  saveFile?: (f: DownloadedFile) => void;
}) {
  const canAdvance = canAdvanceAttendanceClose(permissions);
  const canRevert = canRevertAttendanceClose(permissions);
  const months = useMemo(() => recentMonths(today.slice(0, 7)), [today]);
  const [list, setList] = useState<MonthRow[] | null>(null);
  const [att, setAtt] = useState<PeriodDetail | null | 'error'>(null);
  const [pay, setPay] = useState<PeriodDetail | null | 'error'>(null);
  const [close, setClose] = useState<CloseView | null>(null);
  const [confirmed, setConfirmed] = useState<Confirmed | null>(null);
  const [rejected, setRejected] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  const [advancing, setAdvancing] = useState(false);
  const [reverting, setReverting] = useState(false);
  const [revertReason, setRevertReason] = useState('');
  const [revertError, setRevertError] = useState<string | null>(null);
  const [exportUnit, setExportUnit] = useState<PayrollExportUnit>('MINUTE');
  const [exportExternalNo, setExportExternalNo] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    void Promise.all(months.map(async (m): Promise<MonthRow> => {
      const [a, p] = await Promise.allSettled([api.period(ATTENDANCE_MONTH, m), api.period('PAYROLL_MONTH', m)]);
      return { month: m, attendance: a.status === 'fulfilled' ? a.value : 'error', payroll: p.status === 'fulfilled' ? p.value : 'error' };
    })).then((rows) => { if (alive) setList(rows); });
    return () => { alive = false; };
  }, [api, months, reload]);

  useEffect(() => {
    let alive = true;
    setAtt(null); setPay(null); setClose(null); setConfirmed(null);
    api.period(ATTENDANCE_MONTH, month).then((p) => {
      if (!alive) return;
      setAtt(p);
      if (p.stage === 'CLOSED') api.confirmed(month).then((c) => { if (alive) setConfirmed(c); }, () => { if (alive) setConfirmed(null); });
    }, () => { if (alive) setAtt('error'); });
    api.period('PAYROLL_MONTH', month).then((p) => { if (alive) setPay(p); }, () => { if (alive) setPay('error'); });
    api.closeView(month).then((c) => { if (alive) setClose(c); }, () => { if (alive) setClose(null); });
    return () => { alive = false; };
  }, [api, month, reload]);

  const stage = att && att !== 'error' ? att.stage : null;
  const nextStage = att && att !== 'error' ? att.stages[att.stages.indexOf(att.stage) + 1] ?? null : null;
  /** 되돌리기를 못 하는 이유(null 이면 가능) */
  const revertBlock = (() => {
    if (!stage) return '단계를 불러오는 중이에요';
    if (stage === 'OPEN') return '첫 단계(진행)라 되돌릴 수 없어요';
    if (stage === 'CLOSED') {
      if (pay === null) return '급여 단계를 확인하는 중이에요';
      // 급여 조회 권한이 없어도 서버는 근태 되돌리기 권한으로 급여 단계를 검사한다.
      // 조회에 성공했을 때만 미리 막고, 조회할 수 없으면 revert API가 최종 판단하게 둔다.
      if (pay !== 'error' && pay.stage !== 'INPUT') return `같은 달 급여가 ${stageText(pay.stage)} 단계라 되돌릴 수 없어요. 급여를 입력 단계로 먼저 되돌려 주세요`;
    }
    return null;
  })();
  const blockers = (close?.checklist.items ?? []).filter((i) => !i.resolved);

  const refresh = () => setReload((n) => n + 1);

  const doAdvance = async () => {
    if (!stage) return;
    setBusy(true);
    try {
      await api.advance(month, stage);
      setAdvancing(false);
      setRejected(null);
      toast(`${month} 근태를 ${stageText(nextStage ?? '')} 단계로 넘겼어요`);
    } catch (e) {
      setAdvancing(false);
      setRejected(errText(e, '다음 단계로 넘기지 못했어요'));
    } finally { setBusy(false); refresh(); }
  };

  const submitRevert = async (e: FormEvent) => {
    e.preventDefault();
    if (!stage) return;
    const reason = revertReason.trim();
    if (!reason) { setRevertError('되돌리는 사유를 적어 주세요'); return; }
    if (reason.length > REASON_MAX) { setRevertError(`사유는 ${REASON_MAX}자까지 적을 수 있어요`); return; }
    setBusy(true);
    try {
      await api.revert(month, stage, reason);
      setReverting(false);
      setRejected(null);
      toast(`${month} 근태를 한 단계 되돌렸어요`);
      refresh();
    } catch (err) {
      setRevertError(errText(err, '되돌리지 못했어요'));
    } finally { setBusy(false); }
  };

  // 급여 연계 자료(#427): 마감된 달 + 허용된 회사(급여 구독 또는 운영자 정책) + 마감 담당만 버튼이 보인다. 서버가 다시 막는다.
  const canPayrollExport = canAdvance && stage === 'CLOSED' && close?.payrollExport === true;
  const doPayrollExport = async () => {
    setExporting(true); setExportError(null);
    try {
      saveFile(await api.payrollExport(month, exportUnit, exportExternalNo));
      toast(`${month} 급여 연계 자료를 내려받았어요`);
    } catch (e) {
      setExportError(errText(e, '급여 연계 자료를 내려받지 못했어요'));
    } finally { setExporting(false); }
  };

  const totals = useMemo(() => (confirmed?.employees ?? []).reduce((t, e) => ({
    overtime: t.overtime + e.overtimeMinutes, night: t.night + e.nightMinutes, holiday: t.holiday + e.holidayMinutes + e.holidayExcessMinutes,
  }), { overtime: 0, night: 0, holiday: 0 }), [confirmed]);

  return (
    <>
      <Card i={1}>
        <CardHead title="최근 12개월" sub="귀속월을 누르면 아래에 자세히 보여요" right={<button type="button" className="glass pill" onClick={refresh} aria-label="새로고침"><LuRefreshCw /></button>} />
        {list === null ? <p className="muted code-empty">불러오는 중이에요…</p> : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="월 목록">
              <thead><tr><th>귀속월</th><th>근태 단계</th><th>마지막 변경</th><th>급여 단계</th></tr></thead>
              <tbody>
                {list.map((r) => {
                  const last = r.attendance !== 'error' ? lastChange(r.attendance) : null;
                  return (
                    <tr key={r.month} className={cx(r.month === month && 'on')}>
                      <td className="table__main">
                        <button type="button" className="link" aria-current={r.month === month ? 'true' : undefined} onClick={() => onMonth(r.month)}>{r.month}</button>
                      </td>
                      <td data-label="근태 단계"><StageLine p={r.attendance} label={`${r.month} 근태`} /></td>
                      <td data-label="마지막 변경">{last ? `${at(last.actedAt)} · ${last.actorLoginId ?? '자동'}` : '—'}</td>
                      <td data-label="급여 단계">{r.payroll === 'error' ? '—' : <Badge tone={r.payroll.locked ? 'amber' : 'neutral'}>{stageText(r.payroll.stage)}</Badge>}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      <Card i={2}>
        <CardHead
          title={`${month} 근태 마감`}
          right={
            <Actions finalClose={!!close?.checklist.notice} primary={canAdvance && nextStage && (
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => setAdvancing(true)}>다음 단계로</button>
            )}>
              {canRevert && (
                <button type="button" className="glass pill" disabled={busy || revertBlock !== null} title={revertBlock ?? undefined}
                  onClick={() => { setReverting(true); setRevertReason(''); setRevertError(null); }}>되돌리기</button>
              )}
            </Actions>
          }
        />
        <p className="sm"><span className="muted">근태 </span><StageLine p={att} label="근태" /></p>
        <p className="sm"><span className="muted">급여 </span><StageLine p={pay} label="급여" /></p>
        {canRevert && revertBlock && stage && stage !== 'OPEN' && <p className="muted sm" role="note">되돌리기: {revertBlock}</p>}
        {rejected && <p className="badge badge--red" role="alert">{rejected}</p>}
        <p className="sm muted">
          근무 집계는 근무 집계 탭에서 보고 다시 계산해요. 마감할 때 서버가 재직 사원 집계를 한 번 더 계산해요.
          {onShowSummary && <> <button type="button" className="btn" onClick={onShowSummary}>근무 집계 보기 · 다시 계산</button></>}
        </p>
      </Card>

      <Card i={3}>
        <CardHead title="마감 전 점검" sub={close ? (blockers.length ? `처리할 항목 ${blockers.length}건` : '마감을 막는 항목이 없어요') : '불러오는 중…'} />
        {close?.checklist.notice && <p className="badge badge--amber" role="note">{close.checklist.notice}</p>}
        {blockers.length > 0 && (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="마감 차단 항목">
              <thead><tr><th>사원</th><th>날짜</th><th>종류</th><th /></tr></thead>
              <tbody>
                {blockers.map((b) => (
                  <tr key={`${b.kind}-${b.empId}-${b.workDate}-${b.refId ?? ''}`}>
                    <td className="table__main">{b.empName}({b.empNo})</td>
                    <td data-label="날짜">{b.workDate}</td>
                    <td data-label="종류">{CHECK_KIND_LABEL[b.kind] ?? b.kind}</td>
                    <td className="btn-row code-table__actions"><a className="glass pill" href="#attendanceStatus">근태 현황 보기</a></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      <Card i={4}>
        <CardHead title="마감 이력" sub="다시 마감하면 차수가 늘어요" />
        {(close?.closes.length ?? 0) === 0 && (att === null || att === 'error' || att.history.length === 0)
          ? <p className="muted code-empty">아직 이력이 없어요</p> : (
            <ul className="sm" aria-label="마감 이력">
              {close?.closes.map((c) => (
                <li key={`c${c.closeSeq}`}>{c.closeSeq > 1 ? <Badge tone="amber">재마감 {c.closeSeq}차</Badge> : <Badge tone="green">마감 1차</Badge>} {at(c.closedAt)} · {c.closedBy} · {c.empCount}명</li>
              ))}
              {att && att !== 'error' && att.history.map((h) => (
                <li key={`h${h.histId}`}>
                  {h.action === 'REVERT' ? '되돌림' : '진행'} {h.fromStage ? stageText(h.fromStage) : '—'} → {stageText(h.toStage)} · {at(h.actedAt)} · {h.actorLoginId ?? '자동'}
                  {h.reason && <span className="muted"> (사유: {h.reason})</span>}
                </li>
              ))}
            </ul>
          )}
      </Card>

      {stage === 'CLOSED' && (
        <Card i={5}>
          <CardHead
            title="확정본"
            sub={confirmed ? `${confirmed.closeSeq}차 · ${at(confirmed.closedAt)}` : '불러오는 중…'}
            right={canPayrollExport && (
              <Actions queryPrimary primary={<button type="button" className="btn btn--primary" disabled={exporting} onClick={() => void doPayrollExport()}>급여 연계 자료</button>} />
            )}
          />
          {canPayrollExport && (
            <div className="btn-row" aria-label="급여 연계 자료 선택">
              <label className="field">
                <span className="field__label">시간 표시</span>
                <select className="input" value={exportUnit} onChange={(e) => setExportUnit(e.target.value as PayrollExportUnit)}>
                  {(Object.keys(PAYROLL_EXPORT_UNIT_LABEL) as PayrollExportUnit[]).map((u) => <option key={u} value={u}>{PAYROLL_EXPORT_UNIT_LABEL[u]}</option>)}
                </select>
              </label>
              <label className="sm"><input type="checkbox" checked={exportExternalNo} onChange={(e) => setExportExternalNo(e.target.checked)} /> 외부 사번 사용</label>
              <span className="muted sm">외부 급여 프로그램에 넣는 엑셀(CSV) 파일이에요. 마감 확정본의 일수·시간만 있고 금액은 없어요. 외부 사번이 없는 사원은 사번 그대로 나가요.</span>
            </div>
          )}
          {exportError && <p className="badge badge--red" role="alert">{exportError}</p>}
          {confirmed && (
            <>
              <p className="sm" aria-label="확정본 요약">
                인원 {confirmed.employees.length}명 · 연장 {minutesText(totals.overtime)} · 야간 {minutesText(totals.night)} · 휴일 {minutesText(totals.holiday)}
              </p>
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="사원별 확정본">
                  <thead><tr><th>사원</th><th>근무일</th><th>소정</th><th>연장</th><th>야간</th><th>휴일</th><th>휴가</th></tr></thead>
                  <tbody>
                    {confirmed.employees.map((e) => (
                      <tr key={e.empId}>
                        <td className="table__main">{e.empName}({e.empNo})</td>
                        <td data-label="근무일" className="num">{e.workedDays}/{e.scheduledDays}일</td>
                        <td data-label="소정" className="num">{minutesText(e.regularMinutes)}</td>
                        <td data-label="연장" className="num">{minutesText(e.overtimeMinutes)}</td>
                        <td data-label="야간" className="num">{minutesText(e.nightMinutes)}</td>
                        <td data-label="휴일" className="num">{minutesText(e.holidayMinutes + e.holidayExcessMinutes)}</td>
                        <td data-label="휴가" className="num">{minutesText(e.leaveMinutes)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </>
          )}
        </Card>
      )}

      {canAdvance && <CorrectionsCard api={api} toast={toast} />}
      <ScheduleCard api={api} toast={toast} month={month} canEdit={canAdvance} />

      <Modal open={advancing} onClose={() => setAdvancing(false)} title="다음 단계로">
        <div className="form">
          <p className="sm">{month} 근태를 {stageText(stage ?? '')}에서 <strong>{stageText(nextStage ?? '')}</strong>(으)로 넘길까요?</p>
          {nextStage && ADVANCE_NOTICE[nextStage] && <p className="muted sm" role="note">{ADVANCE_NOTICE[nextStage]}</p>}
          <div className="form__actions">
            <button type="button" className="glass pill" onClick={() => setAdvancing(false)}>닫기</button>
            <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void doAdvance()}>넘기기</button>
          </div>
        </div>
      </Modal>

      <Modal open={reverting} onClose={() => setReverting(false)} title="근태 단계 되돌리기">
        <form className="form" onSubmit={(e) => void submitRevert(e)} noValidate aria-label="되돌리기">
          <p className="sm">{month} 근태를 {stageText(stage ?? '')}에서 한 단계 되돌려요. 마감을 되돌린 뒤 다시 마감하면 집계와 급여 입력 원장이 새로 바뀌어요.</p>
          <label className="field">
            <span className="field__label">사유</span>
            <textarea className="input" rows={3} maxLength={REASON_MAX} value={revertReason} onChange={(e) => setRevertReason(e.target.value)} />
          </label>
          {revertError && <p className="badge badge--red" role="alert">{revertError}</p>}
          <div className="form__actions">
            <button type="button" className="glass pill" onClick={() => setReverting(false)}>닫기</button>
            <button type="submit" className="btn btn--primary" disabled={busy}>되돌리기</button>
          </div>
        </form>
      </Modal>
    </>
  );
}

/** 마감 후 수정 요청(근태 월만). 승인된 건만 처리(되돌려 다시 마감 / 다음 달 소급)할 수 있다. */
function CorrectionsCard({ api, toast }: { api: AttendanceCloseApi; toast: (text: string) => void }) {
  const [status, setStatus] = useState<CorrectionStatus | ''>('APPROVED');
  const [rows, setRows] = useState<CorrectionRow[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [target, setTarget] = useState<CorrectionRow | null>(null);
  const [resolution, setResolution] = useState<'REVERT' | 'RETRO'>('REVERT');
  const [note, setNote] = useState('');
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    setError(null);
    api.corrections(status || undefined).then((r) => { if (alive) setRows(r.filter((x) => x.kind === ATTENDANCE_MONTH)); },
      (e) => { if (alive) { setRows([]); setError(errText(e, '수정 요청을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, status, reload]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!target) return;
    if (note.length > REASON_MAX) { setFormError(`메모는 ${REASON_MAX}자까지 적을 수 있어요`); return; }
    setBusy(true);
    try {
      await api.resolve(target.correctionId, resolution, note.trim());
      setTarget(null);
      toast('수정 요청을 처리했어요');
      setReload((n) => n + 1);
    } catch (err) {
      setFormError(errText(err, '처리하지 못했어요'));
    } finally { setBusy(false); }
  };

  return (
    <Card i={6}>
      <CardHead
        title="마감 후 수정 요청"
        right={
          <select className="input" aria-label="수정 요청 상태" value={status} onChange={(e) => setStatus(e.target.value as CorrectionStatus | '')}>
            {CORRECTION_FILTERS.map((s) => <option key={s} value={s}>{s ? CORRECTION_STATUS_LABEL[s] : '전체'}</option>)}
          </select>
        }
      />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {rows === null ? <p className="muted code-empty">불러오는 중이에요…</p> : rows.length === 0 ? <p className="muted code-empty">수정 요청이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="수정 요청 목록">
            <thead><tr><th>요청자</th><th>귀속월</th><th>내용</th><th>상태</th><th /></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.correctionId}>
                  <td className="table__main">{r.requesterName ?? r.requesterLoginId ?? '—'}</td>
                  <td data-label="귀속월">{r.month}</td>
                  <td data-label="내용">{r.content}</td>
                  <td data-label="상태">
                    {CORRECTION_STATUS_LABEL[r.status]}
                    {r.resolution && <span className="muted sm"> ({RESOLUTION_LABEL[r.resolution]}{r.resolveNote ? `: ${r.resolveNote}` : ''})</span>}
                  </td>
                  <td className="btn-row code-table__actions">
                    {r.status === 'APPROVED' && (
                      <button type="button" className="glass pill" onClick={() => { setTarget(r); setResolution('REVERT'); setNote(''); setFormError(null); }}>처리</button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <Modal open={target !== null} onClose={() => setTarget(null)} title="수정 요청 처리">
        {target && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="수정 요청 처리">
            <p className="sm">{target.requesterName ?? target.requesterLoginId} · {target.month} · {target.content}</p>
            <div className="btn-row" role="radiogroup" aria-label="처리 방법">
              {(['REVERT', 'RETRO'] as const).map((r) => (
                <label key={r} className="sm"><input type="radio" name="resolution" checked={resolution === r} onChange={() => setResolution(r)} /> {RESOLUTION_LABEL[r]}</label>
              ))}
            </div>
            <p className="muted sm">되돌려 다시 마감: 이 화면에서 그 달을 되돌리고 고친 뒤 다시 마감해요. 다음 달 소급: 급여 입력 원장에 소급 조정으로 넣어요.</p>
            <label className="field">
              <span className="field__label">메모</span>
              <textarea className="input" rows={2} maxLength={REASON_MAX} value={note} onChange={(e) => setNote(e.target.value)} />
            </label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="glass pill" onClick={() => setTarget(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>처리하기</button>
            </div>
          </form>
        )}
      </Modal>
    </Card>
  );
}

const DAYS = Array.from({ length: DAY_MAX }, (_, i) => String(i + 1));

/** 마감 일정(#220): 귀속월 다음 달의 검토 시작일·마감일(1~28)과 자동 진행. */
function ScheduleCard({ api, toast, month, canEdit }: { api: AttendanceCloseApi; toast: (text: string) => void; month: string; canEdit: boolean }) {
  const [view, setView] = useState<ScheduleView | null>(null);
  const [reviewDay, setReviewDay] = useState('');
  const [closeDay, setCloseDay] = useState('');
  const [auto, setAuto] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.schedule(month).then((v) => {
      if (!alive) return;
      setView(v);
      setReviewDay(v.reviewDay ? String(v.reviewDay) : '');
      setCloseDay(v.closeDay ? String(v.closeDay) : '');
      setAuto(v.autoAdvance);
    }, (e) => { if (alive) setError(errText(e, '마감 일정을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, month, reload]);

  const save = async (e: FormEvent) => {
    e.preventDefault();
    const req = validateSchedule(reviewDay, closeDay, auto);
    if (typeof req === 'string') { setError(req); return; }
    setBusy(true); setError(null);
    try {
      await api.saveSchedule(req);
      toast('마감 일정을 저장했어요');
      setReload((n) => n + 1);
    } catch (err) {
      setError(errText(err, '저장하지 못했어요'));
    } finally { setBusy(false); }
  };

  const clear = async () => {
    setBusy(true); setError(null);
    try {
      await api.deleteSchedule();
      toast('마감 일정을 지웠어요');
      setReload((n) => n + 1);
    } catch (err) {
      setError(errText(err, '지우지 못했어요'));
    } finally { setBusy(false); }
  };

  return (
    <Card i={7}>
      <CardHead
        title="마감 일정"
        sub={view?.configured
          ? `${month}분: 검토 ${view.reviewFrom ?? '—'}부터 · 마감 ${view.closeOn ?? '—'}${view.autoAdvance ? ' · 자동 진행' : ''}`
          : '일정이 없어요. 담당자가 직접 단계를 넘겨요'}
      />
      <form className="form" onSubmit={(e) => void save(e)} noValidate aria-label="마감 일정">
        <p className="muted sm">귀속월 다음 달의 날짜로 정해요(1~{DAY_MAX}일). 자동 진행을 켜면 매일 새벽 기한이 된 단계로 한 단계씩 넘기고, 점검 항목이 남으면 검토에 머물러요.</p>
        <div className="btn-row">
          <label className="field">
            <span className="field__label">검토 시작일</span>
            <select className="input" disabled={!canEdit} value={reviewDay} onChange={(e) => setReviewDay(e.target.value)}>
              <option value="">고르기</option>
              {DAYS.map((d) => <option key={d} value={d}>{d}일</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field__label">마감일</span>
            <select className="input" disabled={!canEdit} value={closeDay} onChange={(e) => setCloseDay(e.target.value)}>
              <option value="">고르기</option>
              {DAYS.map((d) => <option key={d} value={d}>{d}일</option>)}
            </select>
          </label>
          <span className="sm">자동 진행 {canEdit ? <Toggle checked={auto} onChange={setAuto} label="자동 진행" /> : (auto ? '켜짐' : '꺼짐')}</span>
        </div>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {canEdit && (
          <div className="form__actions">
            {view?.configured && <button type="button" className="glass pill" disabled={busy} onClick={() => void clear()}>지우기</button>}
            <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
          </div>
        )}
      </form>
    </Card>
  );
}
