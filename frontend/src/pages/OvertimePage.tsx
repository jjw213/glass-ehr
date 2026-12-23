import { useEffect, useState, type FormEvent } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, PageHead, TimeField } from '../components/ui';
import {
  earliestPostDate, hm, overtimeApi, plannedMinutes, PRE_ONLY, REASON_MAX, seoulNowLocal, shortDateTime, STATUS_LABEL, STATUS_TONE,
  timingLabel, validateOvertime, WORK_KIND_LABEL,
  type OvertimeApi, type OvertimeInput, type OvertimeRequestView, type RequestPolicy, type WorkKind,
} from '../api/overtime';

/**
 * 연장·휴일근로 사전 신청 (#30, 모든 사원). 신청하면 공통 결재로 올라가고, 결재는 '결재함' 화면에서 한다.
 * 1주 연장근로 한도(근로기준법 제53조 제1항)는 마지막 승인 때 서버가 legal_rate 기준으로 검사한다. 화면은 계산하지 않는다.
 */
export function OvertimePage() {
  return <OvertimeWorkspace api={overtimeApi} now={seoulNowLocal} />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const EMPTY: OvertimeInput = { workKind: 'OVERTIME', startAt: '', endAt: '', breakMinutes: 0, reason: '' };

/** 화면 본문. now 는 Asia/Seoul 'YYYY-MM-DDTHH:mm' 을 돌려준다(테스트에서 고정). */
export function OvertimeWorkspace({ api, now }: { api: OvertimeApi; now: () => string }) {
  const [rows, setRows] = useState<OvertimeRequestView[] | null>(null);
  const [listError, setListError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  // 법인 신청 시점 설정(#372). 불러오기 전·실패 시에는 사전 신청만으로 본다(서버가 다시 검사).
  const [policy, setPolicy] = useState<RequestPolicy>(PRE_ONLY);

  useEffect(() => {
    let alive = true;
    api.policy().then((p) => { if (alive) setPolicy(p); }, () => undefined);
    return () => { alive = false; };
  }, [api]);

  useEffect(() => {
    let alive = true;
    api.mine().then((l) => { if (alive) { setRows(l); setListError(null); } }, (e: unknown) => {
      if (alive) { setRows([]); setListError(errorOf(e, '신청 목록을 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [api, reload]);

  return (
    <>
      <PageHead title="연장·휴일근로 신청" sub={policy.postAllowed
        ? '근로 전에 미리 신청하거나, 끝난 근로를 사후에 신청해 승인을 받아요. 결재 진행은 결재함에서 볼 수 있어요'
        : '근로 전에 미리 신청해 승인을 받아요. 결재 진행은 결재함에서 볼 수 있어요'} />
      <RequestForm api={api} now={now} policy={policy} onDone={() => setReload((n) => n + 1)} />
      <Card i={2} className="emp-list">
        <CardHead title="내 신청" sub="최근 신청 순이에요" right={
          <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>
        } />
        {listError && <p className="badge badge--red" role="alert">{listError}</p>}
        {rows === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : rows.length === 0 ? (
          <p className="muted code-empty">신청한 내역이 없어요</p>
        ) : (
          <div className="table-wrap">
          <table className="emp-table ot-table table--cards" aria-label="내 연장·휴일근로 신청">
            <thead><tr><th>구분</th><th>신청 시점</th><th>근로일</th><th>시간</th><th>예정</th><th>사유</th><th>상태</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.requestId}>
                  <td className="table__main">{WORK_KIND_LABEL[r.workKind]}</td>
                  <td data-label="신청 시점"><Badge tone={r.post ? 'amber' : 'neutral'}>{timingLabel(r)}</Badge></td>
                  <td data-label="근로일">{r.workDate}</td>
                  <td className="num" data-label="시간">{shortDateTime(r.startAt)} ~ {shortDateTime(r.endAt)}{r.breakMinutes > 0 && <span className="muted"> (휴게 {r.breakMinutes}분)</span>}</td>
                  <td className="num" data-label="예정">{hm(r.plannedMinutes)}</td>
                  <td data-label="사유">{r.reason}</td>
                  <td data-label="상태"><Badge tone={STATUS_TONE[r.status]}>{STATUS_LABEL[r.status]}</Badge></td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
        )}
      </Card>
    </>
  );
}

function RequestForm({ api, now, policy, onDone }: { api: OvertimeApi; now: () => string; policy: RequestPolicy; onDone: () => void }) {
  const [input, setInput] = useState<OvertimeInput>(EMPTY);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // 신청 후 날짜·시각 칸을 비우려고 다시 그린다(칸이 반쯤 입력된 상태를 따로 들고 있어서)
  const [resetKey, setResetKey] = useState(0);
  const set = <K extends keyof OvertimeInput>(k: K, v: OvertimeInput[K]) => setInput((p) => ({ ...p, [k]: v }));
  const planned = input.startAt && input.endAt && input.endAt > input.startAt ? plannedMinutes(input) : null;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    const err = validateOvertime(input, now(), policy);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    try {
      const created = await api.create(input);
      setInput(EMPTY);
      setResetKey((k) => k + 1);
      const kind = created?.post ? '사후 신청했어요' : '신청했어요';
      setNotice(created?.designatedLeaveWarning
        ? `${kind}. 주의: ${created.designatedLeaveWarning} 결재자는 승인 사유를 적어야 해요`
        : created?.noRecord
          ? `${kind}. 그 날 출퇴근 기록이 없어 결재 화면에 "기록 없음"으로 표시돼요`
          : `${kind}. 결재가 끝나면 상태가 바뀌어요`);
      onDone();
    } catch (ex) {
      setError(errorOf(ex, '신청하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const earliest = earliestPostDate(policy, now());
  return (
    <Card i={1}>
      <CardHead title="새 신청" sub="1주 연장근로 한도(근로기준법 제53조 제1항)는 승인할 때 휴일근로를 포함해 검사해요" />
      {earliest && (
        <p className="muted ot-form__note" role="note">
          끝난 근로는 근무일로부터 {policy.postDeadlineDays}일 이내({earliest}부터) 사후 신청할 수 있어요. 그 날 출퇴근 기록 안의 시간만, 근태 마감 전까지 받아요
        </p>
      )}
      <form className="ot-form" onSubmit={submit} aria-label="연장·휴일근로 신청">
        <label className="field">
          <span className="field__label">근로 구분</span>
          <select className="input" value={input.workKind} onChange={(e) => set('workKind', e.target.value as WorkKind)}>
            {(Object.keys(WORK_KIND_LABEL) as WorkKind[]).map((k) => <option key={k} value={k}>{WORK_KIND_LABEL[k]}</option>)}
          </select>
        </label>
        <DateTimeField key={`s${resetKey}`} label="시작" min={earliest ?? undefined} value={input.startAt} onChange={(v) => set('startAt', v)} />
        <DateTimeField key={`e${resetKey}`} label="종료" value={input.endAt} onChange={(v) => set('endAt', v)} />
        <label className="field">
          <span className="field__label">휴게(분)</span>
          <input className="input" type="number" min={0} step={1} value={input.breakMinutes}
            onChange={(e) => set('breakMinutes', e.target.value === '' ? 0 : Number(e.target.value))} />
        </label>
        <label className="field ot-form__wide">
          <span className="field__label">사유</span>
          <textarea className="input" rows={2} maxLength={REASON_MAX} value={input.reason} onChange={(e) => set('reason', e.target.value)} />
        </label>
        <div className="ot-form__foot ot-form__wide">
          <span className="muted">{planned !== null && planned > 0 ? `예정 근로 ${hm(planned)}` : ''}</span>
          <button className="glass pill" type="submit" disabled={busy}>{busy ? '신청 중…' : '신청'}</button>
        </div>
      </form>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {notice && <p className="badge badge--green" role="status">{notice}</p>}
    </Card>
  );
}

/** 'YYYY-MM-DDTHH:mm' 한 값을 날짜(DateField)와 시각(TimeField) 두 칸으로 입력한다. 둘 다 채워져야 값이 되고, 아니면 ''. */
function DateTimeField({ label, min, value, onChange }: { label: string; min?: string; value: string; onChange: (v: string) => void }) {
  const [date, setDate] = useState(value.slice(0, 10));
  const [time, setTime] = useState(value.slice(11, 16));
  const update = (d: string, t: string) => { setDate(d); setTime(t); onChange(d && t ? `${d}T${t}` : ''); };
  return (
    <div className="field">
      <span className="field__label">{label}</span>
      <div className="datetime-pair">
        <DateField aria-label={`${label} 날짜`} min={min} value={date} onChange={(d) => update(d, time)} />
        <TimeField aria-label={`${label} 시각`} value={time} onChange={(t) => update(date, t)} />
      </div>
    </div>
  );
}
