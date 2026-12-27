import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuChevronLeft, LuChevronRight, LuRefreshCw } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, PageHead } from '../components/ui';
import { attendanceCodeApi, processLabel, type AttendanceCode, type AttendanceCodeApi } from '../api/attendanceCodes';
import {
  addMonths, calendarCells, fileToBase64, LEAVE_REASON_MAX, LEAVE_STATUS_LABEL, LEAVE_STATUS_TONE, leaveApi, monthRange, proofUrl,
  MATERNITY, seoulToday, SPLIT_REASON_LABEL, SPOUSE_MATERNITY, STATUTORY_LEAVE_CODES, UNIT_LABEL, validateLeave,
  type BalanceView, type BirthInput, type LeaveApi, type LeaveInput, type LeaveStatus, type LeaveUnit, type LeaveView,
  type SplitReason, type TeamView,
} from '../api/leave';
import { daysText } from '../api/leaveGrants';
import { useData } from '../state/store';
import { SupportBlockedNote, useSupportBlocked } from '../state/support';

/**
 * 휴가 신청·잔여 조회·개인 캘린더·팀 휴가 현황 (#34, 모든 사원).
 * 휴가 종류와 단위·증빙·한도는 근태코드(LEAVE_TYPE)를 따른다. 일수·잔여 초과·휴일 제외는 서버가 판정한다.
 * 신청은 공통 결재로 올라가며, 반려(연차는 시기변경권 행사, 근로기준법 제60조 제5항 단서)는 결재함에서 사유와 함께 한다.
 */
export function LeavePage() {
  const { me } = useData();
  if (me.empId == null) {
    return (
      <>
        <PageHead title="휴가 신청" sub="사원과 연결된 계정만 휴가를 신청할 수 있어요" />
      </>
    );
  }
  return <LeaveWorkspace api={leaveApi} codeApi={attendanceCodeApi} empId={me.empId} today={seoulToday()} />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const SHOWN: LeaveStatus[] = ['IN_PROGRESS', 'APPROVED'];
const REQUESTABLE_PROCESS_TYPES = new Set(['ANNUAL', 'COMPANY', 'UNPAID']);
const DOW = ['일', '월', '화', '수', '목', '금', '토'];

/** 화면 본문. today 는 Asia/Seoul 'YYYY-MM-DD'(테스트에서 고정). */
export function LeaveWorkspace({ api, codeApi, empId, today }: { api: LeaveApi; codeApi: AttendanceCodeApi; empId: number; today: string }) {
  const [codes, setCodes] = useState<AttendanceCode[]>([]);
  const [month, setMonth] = useState(today.slice(0, 7));
  const [mine, setMine] = useState<LeaveView[] | null>(null);
  const [balance, setBalance] = useState<BalanceView | null>(null);
  const [team, setTeam] = useState<TeamView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [teamError, setTeamError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    codeApi.list('LEAVE_TYPE').then((l) => {
      if (alive) setCodes(l.filter((c) => c.active && (REQUESTABLE_PROCESS_TYPES.has(c.processType)
        || (c.processType === 'STATUTORY' && STATUTORY_LEAVE_CODES.has(c.code)))));
    }, (e: unknown) => {
      if (alive) setError(errorOf(e, '휴가 종류를 불러오지 못했어요'));
    });
    return () => { alive = false; };
  }, [codeApi]);

  useEffect(() => {
    let alive = true;
    const { from, to } = monthRange(month);
    Promise.all([api.list(empId, from, to), api.balance(empId)]).then(([l, b]) => {
      if (alive) { setMine(l); setBalance(b); setError(null); }
    }, (e: unknown) => { if (alive) { setMine([]); setError(errorOf(e, '휴가 내역을 불러오지 못했어요')); } });
    api.team(from, to).then((t) => { if (alive) { setTeam(t); setTeamError(null); } }, (e: unknown) => {
      if (alive) { setTeam(null); setTeamError(errorOf(e, '팀 휴가 현황을 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [api, empId, month, reload]);

  const myItems = useMemo(() => (mine ?? []).filter((r) => SHOWN.includes(r.status)).flatMap((r) =>
    r.leaveDays.map((d) => ({ date: d.date, label: `${r.leaveTypeName}${r.unit === 'DAY' ? '' : ` ${UNIT_LABEL[r.unit]}`}`, status: r.status }))), [mine]);
  const teamItems = useMemo(() => (team?.leaves ?? []).flatMap((r) =>
    r.leaveDates.map((date) => ({ date, label: `${r.empName} ${r.unit === 'DAY' ? r.leaveTypeName : UNIT_LABEL[r.unit]}`, status: r.status }))), [team]);

  const monthNav = (
    <div className="leave-month">
      <button className="glass pill" onClick={() => setMonth((m) => addMonths(m, -1))} aria-label="이전 달"><LuChevronLeft /></button>
      <strong>{month}</strong>
      <button className="glass pill" onClick={() => setMonth((m) => addMonths(m, 1))} aria-label="다음 달"><LuChevronRight /></button>
      <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>
    </div>
  );

  return (
    <>
      <PageHead title="휴가 신청" sub="연차·반차와 회사 휴가를 신청하고 잔여일수를 확인해요. 결재 진행은 결재함에서 볼 수 있어요" />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <BalanceCard balance={balance} />
      <RequestForm api={api} codes={codes} onDone={() => setReload((n) => n + 1)} />
      <Card i={3}>
        <CardHead title="내 휴가 캘린더" sub="결재 중·승인된 휴가만 표시해요" right={monthNav} />
        <LeaveCalendar month={month} today={today} items={myItems} label="내 휴가 캘린더" />
        <MyList rows={mine} />
      </Card>
      <Card i={4} className="emp-list">
        <CardHead title="팀 휴가 현황" sub={`${month} · 우리 부서의 결재 중·승인된 휴가`} />
        {teamError ? <p className="muted code-empty">{teamError}</p> : team === null ? <p className="muted code-empty">불러오는 중…</p> : (
          <>
            <LeaveCalendar month={month} today={today} items={teamItems} label="팀 휴가 캘린더" />
            {team.leaves.length === 0 ? <p className="muted code-empty">이 달에 휴가 간 팀원이 없어요</p> : (
              <div className="table-wrap">
              <table className="emp-table table--cards" aria-label="팀 휴가 목록">
                <thead><tr><th>이름</th><th>종류</th><th>기간</th><th>상태</th></tr></thead>
                <tbody>
                  {team.leaves.map((r) => (
                    <tr key={r.requestId}>
                      <td className="table__main">{r.empName}</td>
                      <td data-label="종류">{r.leaveTypeName}{r.unit !== 'DAY' && ` (${UNIT_LABEL[r.unit]})`}</td>
                      <td data-label="기간">{r.startDate === r.endDate ? r.startDate : `${r.startDate} ~ ${r.endDate}`}</td>
                      <td data-label="상태"><Badge tone={LEAVE_STATUS_TONE[r.status]}>{LEAVE_STATUS_LABEL[r.status]}</Badge></td>
                    </tr>
                  ))}
                </tbody>
              </table>
              </div>
            )}
          </>
        )}
      </Card>
    </>
  );
}

function BalanceCard({ balance }: { balance: BalanceView | null }) {
  return (
    <Card i={1}>
      <CardHead title="잔여 휴가" sub={balance ? `${balance.asOf} 기준 · 결재 중인 신청도 미리 뺐어요` : '불러오는 중…'}
        right={balance && <strong aria-label="오늘 쓸 수 있는 연차">연차 {daysText(balance.annualRemainingToday)}일</strong>} />
      {balance && balance.grants.length > 0 && (
        <div className="table-wrap">
        <table className="emp-table table--cards" aria-label="연차 발생 내역">
          <thead><tr><th>발생일</th><th>사용 기한</th><th>발생</th><th>사용</th><th>결재 중</th><th>잔여</th></tr></thead>
          <tbody>
            {balance.grants.map((g) => (
              <tr key={`${g.accrualKind}-${g.grantDate}`}>
                <td className="table__main">{g.grantDate}</td><td data-label="사용 기한">{g.lastUsableDate}</td>
                <td className="num" data-label="발생">{daysText(g.accrued)}</td><td className="num" data-label="사용">{daysText(g.used)}</td><td className="num" data-label="결재 중">{daysText(g.pending)}</td>
                <td className="num" data-label="잔여">{daysText(g.remaining)}{!g.usableToday && <span className="muted"> (오늘 사용 불가)</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
        </div>
      )}
      {balance && balance.types.length > 0 && (
        <div className="table-wrap">
        <table className="emp-table table--cards" aria-label="휴가 종류별 사용">
          <thead><tr><th>휴가 종류</th><th>연도</th><th>사용</th><th>한도</th><th>잔여</th></tr></thead>
          <tbody>
            {balance.types.map((t) => (
              <tr key={t.leaveTypeCode}>
                <td className="table__main">{t.leaveTypeName}</td><td data-label="연도">{t.year}</td><td className="num" data-label="사용">{daysText(t.used)}</td>
                <td className="num" data-label="한도">{t.limit != null ? daysText(t.limit) : '없음'}</td><td className="num" data-label="잔여">{t.remaining != null ? daysText(t.remaining) : '-'}</td>
              </tr>
            ))}
          </tbody>
        </table>
        </div>
      )}
    </Card>
  );
}

const unitsOf = (c: AttendanceCode | undefined): LeaveUnit[] => {
  if (!c?.leave) return ['DAY'];
  const u: LeaveUnit[] = [];
  if (c.leave.unitDay) u.push('DAY');
  if (c.leave.unitHalfDay) u.push('HALF_AM', 'HALF_PM');
  return u;
};

const EMPTY: LeaveInput = { leaveTypeCode: '', unit: 'DAY', startDate: '', endDate: '', reason: '', proof: null };
const EMPTY_BIRTH: BirthInput = { dueDate: null, birthDate: null, multipleBirth: null, premature: null, prenatalSplitReason: null };

/** 출산 정보 입력(출산전후휴가·배우자 출산휴가, #36). 일수·산후 최소 일수·기한 판정은 서버가 법령 기준값으로 한다. */
function BirthFields({ code, birth, onChange }: { code: string; birth: BirthInput; onChange: (b: BirthInput) => void }) {
  const set = <K extends keyof BirthInput>(k: K, v: BirthInput[K]) => onChange({ ...birth, [k]: v });
  const maternity = code === MATERNITY;
  return (
    <>
      <label className="field">
        <span className="field__label">출산예정일</span>
        <DateField value={birth.dueDate ?? ''} onChange={(v) => set('dueDate', v || null)} />
      </label>
      <label className="field">
        <span className="field__label">실제 출산일</span>
        <DateField value={birth.birthDate ?? ''} onChange={(v) => set('birthDate', v || null)} />
      </label>
      {maternity && (
        <>
          <label className="field">
            <span className="field__label">다태아</span>
            <input type="checkbox" checked={!!birth.multipleBirth} onChange={(e) => set('multipleBirth', e.target.checked)} />
          </label>
          <label className="field">
            <span className="field__label">미숙아 출산</span>
            <input type="checkbox" checked={!!birth.premature} onChange={(e) => set('premature', e.target.checked)} />
          </label>
          <label className="field ot-form__wide">
            <span className="field__label">출산 전 분할 사유</span>
            <select className="input" value={birth.prenatalSplitReason ?? ''}
              onChange={(e) => set('prenatalSplitReason', (e.target.value || null) as SplitReason | null)}>
              <option value="">분할하지 않음</option>
              {(Object.keys(SPLIT_REASON_LABEL) as SplitReason[]).map((k) => <option key={k} value={k}>{SPLIT_REASON_LABEL[k]}</option>)}
            </select>
          </label>
        </>
      )}
    </>
  );
}

function RequestForm({ api, codes, onDone }: { api: LeaveApi; codes: AttendanceCode[]; onDone: () => void }) {
  const [input, setInput] = useState<LeaveInput>(EMPTY);
  const [file, setFile] = useState<File | null>(null);
  const [fileKey, setFileKey] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // 지원 전환 중 휴가 신청은 서버가 막는다(#197). 버튼도 비활성화해 전환 세션에서 신청하지 않도록 안내한다.
  const blocked = useSupportBlocked();
  const code = codes.find((c) => c.code === input.leaveTypeCode);
  const units = unitsOf(code);
  const unit = units.includes(input.unit) ? input.unit : units[0] ?? 'DAY';
  const half = unit !== 'DAY';
  const proofRequired = !!code?.leave?.proofRequired;
  const birthNeeded = input.leaveTypeCode === MATERNITY || input.leaveTypeCode === SPOUSE_MATERNITY;
  const set = <K extends keyof LeaveInput>(k: K, v: LeaveInput[K]) => setInput((p) => ({ ...p, [k]: v }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (blocked) return;
    setNotice(null);
    const birth = birthNeeded ? (input.leaveTypeCode === MATERNITY
      ? { ...EMPTY_BIRTH, ...input.birth, multipleBirth: !!input.birth?.multipleBirth, premature: !!input.birth?.premature }
      : { ...EMPTY_BIRTH, dueDate: input.birth?.dueDate ?? null, birthDate: input.birth?.birthDate ?? null }) : null;
    const body: LeaveInput = { ...input, unit, endDate: half ? input.startDate : input.endDate, birth };
    const err = validateLeave(body) ?? (units.length === 0 ? '이 휴가 종류는 일·반차 단위 신청을 받지 않아요' : null)
      ?? (proofRequired && !file ? '이 휴가는 증빙 파일을 첨부해야 해요' : null);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    try {
      const proof = proofRequired && file ? { fileName: file.name, contentBase64: await fileToBase64(file) } : null;
      const r = await api.create({ ...body, proof });
      setInput(EMPTY);
      setFile(null);
      setFileKey((k) => k + 1);
      setNotice(`${daysText(r.days)}일 신청했어요. 결재가 끝나면 상태가 바뀌어요`);
      onDone();
    } catch (ex) {
      setError(errorOf(ex, '신청하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card i={2}>
      <CardHead title="새 신청" sub="휴일·휴무일은 일수에서 빠져요. 잔여일수를 넘으면 신청할 수 없어요" />
      <form className="ot-form" onSubmit={submit} aria-label="휴가 신청">
        <label className="field">
          <span className="field__label">휴가 종류</span>
          <select className="input" value={input.leaveTypeCode} onChange={(e) => set('leaveTypeCode', e.target.value)}>
            <option value="">선택</option>
            {codes.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">단위</span>
          <select className="input" value={unit} onChange={(e) => set('unit', e.target.value as LeaveUnit)}>
            {units.map((u) => <option key={u} value={u}>{UNIT_LABEL[u]}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">{half ? '날짜' : '시작일'}</span>
          <DateField value={input.startDate} onChange={(v) => set('startDate', v)} />
        </label>
        {!half && (
          <label className="field">
            <span className="field__label">종료일</span>
            <DateField value={input.endDate} onChange={(v) => set('endDate', v)} />
          </label>
        )}
        {birthNeeded && (
          <BirthFields code={input.leaveTypeCode} birth={input.birth ?? EMPTY_BIRTH} onChange={(b) => set('birth', b)} />
        )}
        <label className="field ot-form__wide">
          <span className="field__label">사유</span>
          <textarea className="input" rows={2} maxLength={LEAVE_REASON_MAX} value={input.reason} onChange={(e) => set('reason', e.target.value)} />
        </label>
        {proofRequired && (
          <label className="field ot-form__wide">
            <span className="field__label">증빙 파일</span>
            <input key={fileKey} className="input" type="file" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
          </label>
        )}
        <div className="ot-form__foot ot-form__wide">
          <span className="muted">{code ? describe(code) : ''}</span>
          <button className="glass pill" type="submit" disabled={busy || !!blocked} title={blocked ?? undefined}>{busy ? '신청 중…' : '신청'}</button>
        </div>
      </form>
      <SupportBlockedNote />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {notice && <p className="badge badge--green" role="status">{notice}</p>}
    </Card>
  );
}

function describe(c: AttendanceCode): string {
  const parts = [processLabel('LEAVE_TYPE', c.processType)];
  if (c.leave) {
    parts.push(c.leave.paid === null ? '유급 기간은 법령 기준' : c.leave.paid ? '유급' : '무급');
    if (c.leave.annualLimitDays != null) parts.push(`연 ${c.leave.annualLimitDays}일 한도`);
    if (c.leave.proofRequired) parts.push('증빙 필요');
  }
  return parts.join(' · ');
}

function LeaveCalendar({ month, today, items, label }: {
  month: string; today: string; items: { date: string; label: string; status: LeaveStatus }[]; label: string;
}) {
  const byDate = new Map<string, typeof items>();
  for (const it of items) byDate.set(it.date, [...(byDate.get(it.date) ?? []), it]);
  return (
    <div className="leave-cal" role="grid" aria-label={label}>
      {DOW.map((d) => <div key={d} className="leave-cal__dow" role="columnheader">{d}</div>)}
      {calendarCells(month).map((date, i) => date === null ? <div key={`e${i}`} className="leave-cal__cell leave-cal__cell--empty" /> : (
        <div key={date} role="gridcell" data-date={date} className={`leave-cal__cell${date === today ? ' leave-cal__cell--today' : ''}`}>
          <span>{Number(date.slice(8))}</span>
          {(byDate.get(date) ?? []).map((it, j) => (
            <span key={j} className={`leave-cal__item leave-cal__item--${it.status}`} title={LEAVE_STATUS_LABEL[it.status]}>{it.label}</span>
          ))}
        </div>
      ))}
    </div>
  );
}

function MyList({ rows }: { rows: LeaveView[] | null }) {
  if (rows === null) return <p className="muted code-empty">불러오는 중…</p>;
  if (rows.length === 0) return <p className="muted code-empty">이 달에 신청한 휴가가 없어요</p>;
  return (
    <div className="table-wrap">
    <table className="emp-table table--cards" aria-label="내 휴가 신청">
      <thead><tr><th>종류</th><th>기간</th><th>일수</th><th>사유</th><th>상태</th></tr></thead>
      <tbody>
        {rows.map((r) => (
          <tr key={r.requestId}>
            <td className="table__main">{r.leaveTypeName}{r.unit !== 'DAY' && ` (${UNIT_LABEL[r.unit]})`}</td>
            <td data-label="기간">{r.startDate === r.endDate ? r.startDate : `${r.startDate} ~ ${r.endDate}`}</td>
            <td className="num" data-label="일수">{daysText(r.days)}</td>
            <td data-label="사유">{r.reason}{r.hasProof && <> · <a href={proofUrl(r.requestId)}>{r.proofFileName ?? '증빙'}</a></>}</td>
            <td data-label="상태">
              <Badge tone={LEAVE_STATUS_TONE[r.status]}>{LEAVE_STATUS_LABEL[r.status]}</Badge>
              {r.rejectReason && <div className="muted">반려 사유: {r.rejectReason}</div>}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
    </div>
  );
}
