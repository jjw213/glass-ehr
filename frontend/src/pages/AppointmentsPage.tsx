import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { employeeSearchApi, type EmployeeSearchApi } from '../api/employeeSearch';
import { EmployeePicker } from '../components/EmployeePicker';
import { Actions, Badge, Card, CardHead, DateField, Modal, PageHead, cx, vars } from '../components/ui';
import {
  APPT_STATUS_LABEL, appointmentApi, BULK_MAX, cancelLabel, emptyNewHire, isFixedTermType, LEAVE_OF_ABSENCE_TYPE, reasonLabel, registerTypes, toAppointmentBody,
  toNewHireEmployee, typeFields, validateAppointment, validateNewHire,
  type AppointmentApi, type AppointmentFilter, type AppointmentInput, type AppointmentView, type BulkResult, type NewHireInput, type Snapshot,
} from '../api/appointments';
import { codeApi, CODE_GROUP, type Code, type CodeApi } from '../api/codes';
import { employeeApi, flattenDepts, seoulToday, type EmployeeApi, type EmployeeSummary, type FlatDept } from '../api/employees';
import { useCodes } from '../hooks/useCodes';
import { isEmployedOn } from '../lib/orgTree';
import { canManageAppointments, canScreen } from '../nav';
import { useData } from '../state/store';

/**
 * 인사발령 (#60, 인사담당자·관리자). 발령 목록(유형·기간·부서·확정 여부)·등록·확정·취소와 여러 사원 일괄 발령.
 * 발령유형은 공통코드(APPOINTMENT_TYPE)이고, 입력 칸은 코드의 처리방식, 사유 필수 여부는 코드의 사유 규칙이 정한다(#142).
 * 사유 규칙 근거: 근로기준법 제23조 제1항(전직·휴직·징벌의 정당한 이유), 제27조(해고사유 서면통지). 조건부 규칙은 서버가 판단한다.
 * 화면은 메뉴만 숨기고, 실제 차단은 서버(EMP_WRITE·EMP_READ_ALL)가 한다. 일반 사원은 인사기록카드에서 본인 확정 이력만 본다.
 */
export function AppointmentsPage() {
  const { me } = useData();
  // 화면 권한(#248): 진입은 조회, 등록·확정은 저장, 미확정 삭제·취소 발령은 삭제. 실제 차단은 서버가 한다.
  const fallback = canManageAppointments(me.role, me.permissions);
  if (!canScreen(me.screens, 'appointments', 'VIEW', fallback)) {
    return (
      <>
        <PageHead title="인사발령" />
        <Card i={1}>
          <CardHead title="인사담당자만 볼 수 있어요" sub="본인 발령 이력은 인사정보 > 인사기록카드에서 볼 수 있어요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <AppointmentWorkspace api={appointmentApi} employees={employeeApi} codes={codeApi} today={seoulToday()}
    canWrite={canScreen(me.screens, 'appointments', 'WRITE', fallback)} canDelete={canScreen(me.screens, 'appointments', 'DELETE', fallback)} />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

type ConfirmedFilter ='ALL' | 'PENDING' | 'CONFIRMED';
const CONFIRMED_FILTERS: Array<{ id: ConfirmedFilter; label: string; value: boolean | null }> = [
  { id: 'ALL', label: '전체', value: null }, { id: 'PENDING', label: '미확정', value: false }, { id: 'CONFIRMED', label: '확정', value: true },
];

/** 화면 본문. 스토어 없이 api 만 받아서 테스트할 수 있다. today 는 Asia/Seoul 'YYYY-MM-DD'. */
/** canWrite = 등록·일반 발령 확정 버튼, canDelete = 미확정 삭제·취소 발령 등록 및 확정 버튼(화면 권한, 기본은 모두 보임). */
export function AppointmentWorkspace({ api, employees, codes, today, canWrite = true, canDelete = true, employeeSearch = employeeSearchApi }: {
  api: AppointmentApi; employees: EmployeeApi; codes: CodeApi; today: string; canWrite?: boolean; canDelete?: boolean;
  employeeSearch?: EmployeeSearchApi;
}) {
  const grade = useCodes(CODE_GROUP.JOB_GRADE, codes);
  const title = useCodes(CODE_GROUP.JOB_TITLE, codes);
  const appt = useCodes(CODE_GROUP.APPOINTMENT_TYPE, codes);
  const retire = useCodes(CODE_GROUP.RETIREMENT_REASON, codes);
  const leaveType = useCodes(LEAVE_OF_ABSENCE_TYPE, codes);
  const empType = useCodes(CODE_GROUP.EMPLOYMENT_TYPE, codes);
  const location = useCodes(CODE_GROUP.WORK_LOCATION, codes);
  const [emps, setEmps] = useState<EmployeeSummary[]>([]);
  const [depts, setDepts] = useState<FlatDept[]>([]);
  const [baseError, setBaseError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  // 신규 입사자 발령(#446)이 사원을 만들거나 지우므로 등록·삭제 뒤(reload)에도 사원 목록을 다시 읽는다
  useEffect(() => {
    let alive = true;
    Promise.all([employees.list(true), employees.orgTree(today)]).then(([l, t]) => {
      if (!alive) return;
      setEmps(l);
      setDepts(flattenDepts(t.roots));
    }, (e: unknown) => { if (alive) setBaseError(errorOf(e, '사원·조직을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [employees, today, reload]);

  const empName = useCallback((id: number) => {
    const e = emps.find((x) => x.empId === id);
    return e ? `${e.name}(${e.empNo})` : `사원 ${id}`;
  }, [emps]);
  const deptName = useCallback((id: number | null) => (id === null ? '' : depts.find((d) => d.deptId === id)?.name ?? `부서 ${id}`), [depts]);
  const describe = useCallback((s: Snapshot) => [deptName(s.deptId), grade.nameOf(s.jobGradeCode), title.nameOf(s.jobTitleCode), s.status ? APPT_STATUS_LABEL[s.status] : '']
    .filter(Boolean).join(' · '), [deptName, grade, title]);
  const registerable = useMemo(() => registerTypes(appt.codes), [appt.codes]);

  return (
    <>
      <PageHead title="인사발령" sub="발령을 등록하고 확정해야 사원 정보에 반영돼요. 확정된 발령은 취소 발령으로 되돌려요" />
      {baseError && <p className="badge badge--red" role="alert">{baseError}</p>}
      {appt.error && <p className="badge badge--red" role="alert">{appt.error}</p>}
      {canWrite && (
        <RegisterCard api={api} employees={employees} search={employeeSearch} emps={emps} types={registerable} grades={grade.codes} titles={title.codes} retireReasons={retire.codes}
          leaveTypes={leaveType.codes} employmentTypes={empType.codes} locations={location.codes} today={today} empName={empName} onDone={() => setReload((n) => n + 1)} />
      )}
      <ListCard api={api} canWrite={canWrite} canDelete={canDelete} depts={depts} types={appt.codes} typeName={appt.nameOf} leaveTypeName={leaveType.nameOf} empName={empName} describe={describe} reload={reload} onChanged={() => setReload((n) => n + 1)} />
    </>
  );
}

// ---------------------------------------------------------------- 목록·확정·취소

function ListCard({ api, canWrite, canDelete, depts, types, typeName, leaveTypeName, empName, describe, reload, onChanged }: {
  api: AppointmentApi; canWrite: boolean; canDelete: boolean; depts: FlatDept[]; types: Code[]; typeName: (code: string) => string; leaveTypeName: (code: string | null | undefined) => string;
  empName: (id: number) => string; describe: (s: Snapshot) => string; reload: number; onChanged: () => void;
}) {
  const [type, setType] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [deptId, setDeptId] = useState<number | null>(null);
  const [confirmed, setConfirmed] = useState<ConfirmedFilter>('ALL');
  const [rows, setRows] = useState<AppointmentView[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<number | null>(null);
  const [cancelling, setCancelling] = useState<AppointmentView | null>(null);
  const [refresh, setRefresh] = useState(0);

  const filter = useMemo<AppointmentFilter>(() => ({
    type, from, to, deptId, confirmed: CONFIRMED_FILTERS.find((c) => c.id === confirmed)!.value,
  }), [type, from, to, deptId, confirmed]);

  useEffect(() => {
    if (from && to && to < from) { setError('조회 종료일은 시작일 이후여야 해요'); return; }
    let alive = true;
    api.search(filter).then((l) => { if (alive) { setRows(l); setError(null); } }, (e: unknown) => { if (alive) { setRows([]); setError(errorOf(e, '발령 목록을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, filter, from, to, reload, refresh]);

  const act = async (apptId: number, run: () => Promise<unknown>, fallback: string) => {
    setBusy(apptId);
    setError(null);
    try { await run(); onChanged(); setRefresh((n) => n + 1); } catch (e) { setError(errorOf(e, fallback)); } finally { setBusy(null); }
  };

  return (
    <Card i={2} className="emp-list">
      <CardHead title="발령 목록" sub="발령일 순이에요. 부서는 발령 전·후 소속 중 하나로 찾아요" right={
        <button className="glass pill" onClick={() => setRefresh((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>
      } />
      <div className="toolbar appt-filters" role="search" aria-label="발령 검색">
        <select className="input" value={type} onChange={(e) => setType(e.target.value)} aria-label="발령 유형">
          <option value="">전체 유형</option>
          {types.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
        </select>
        <DateField value={from} onChange={setFrom} aria-label="발령일 시작" />
        <DateField value={to} onChange={setTo} aria-label="발령일 끝" />
        <select className="input" value={deptId ?? ''} onChange={(e) => setDeptId(e.target.value ? Number(e.target.value) : null)} aria-label="부서">
          <option value="">전체 부서</option>
          {depts.map((d) => <option key={d.deptId} value={d.deptId}>{'　'.repeat(d.depth)}{d.name}</option>)}
        </select>
        <div className="chips" role="radiogroup" aria-label="확정 여부">
          {CONFIRMED_FILTERS.map((c) => (
            <button key={c.id} role="radio" aria-checked={confirmed === c.id} className={cx('glass pill', confirmed === c.id && 'active')} onClick={() => setConfirmed(c.id)}>{c.label}</button>
          ))}
        </div>
      </div>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {rows === null ? (
        <p className="muted code-empty">불러오는 중…</p>
      ) : rows.length === 0 ? (
        <p className="muted code-empty">조건에 맞는 발령이 없어요</p>
      ) : (
        <table className="emp-table appt-table">
          <thead>
            <tr><th>발령일</th><th>사원</th><th>유형</th><th className="hide-sm">발령번호</th><th>발령 후</th><th className="hide-sm">사유</th><th>상태</th><th>처리</th></tr>
          </thead>
          <tbody>
            {rows.map((a) => (
              <tr key={a.apptId} data-appt={a.apptNo}>
                <td className="num emp-table__no">{a.effectiveDate}</td>
                <td className="emp-table__name"><strong>{empName(a.empId)}</strong></td>
                <td className="emp-table__grade">
                  <Badge tone={a.cancelOfApptId !== null ? 'amber' : 'blue'}>{typeName(a.apptTypeCode)}{a.cancelOfApptId !== null ? ' 취소' : ''}</Badge>
                </td>
                <td className="hide-sm"><code>{a.apptNo}</code></td>
                <td className="emp-table__dept">{describe(a.after)}{a.leaveStartDate ? ` (${[leaveTypeName(a.leaveTypeCode), `${a.leaveStartDate} ~ ${a.leaveEndDate ?? ''}`].filter(Boolean).join(' ')})` : ''}</td>
                <td className="hide-sm">{a.reason}</td>
                <td className="emp-table__status">
                  {a.cancelledByApptId !== null
                    ? <Badge tone="neutral">{cancelLabel(rows, a.cancelledByApptId)}</Badge>
                    : <Badge tone={a.confirmed ? 'green' : 'amber'}>{a.confirmed ? '확정' : '미확정'}</Badge>}
                  {/* #446: 확정 전 신규 입사자 발령은 삭제하면 함께 만든 사원도 지워진다 */}
                  {a.newHire && !a.confirmed && <>{' '}<Badge tone="neutral">신규 입사자</Badge></>}
                </td>
                <td className="appt-actions">
                  {!a.confirmed && (
                    <Actions primary={
                      (a.cancelOfApptId !== null ? canDelete : canWrite) && <button className="btn btn--primary" disabled={busy === a.apptId} onClick={() => void act(a.apptId, () => api.confirm(a.apptId), '확정하지 못했어요')}>확정</button>
                    }>
                      {canDelete && <button className="glass pill" disabled={busy === a.apptId} title={a.newHire ? '삭제하면 함께 등록한 입사예정 사원도 지워져요' : undefined} onClick={() => void act(a.apptId, () => api.remove(a.apptId), '삭제하지 못했어요')}>삭제</button>}
                    </Actions>
                  )}
                  {canDelete && a.confirmed && a.cancelOfApptId === null && a.cancelledByApptId === null && (
                    <button className="glass pill" disabled={busy === a.apptId} onClick={() => setCancelling(a)}>취소 발령</button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <Modal open={cancelling !== null} onClose={() => setCancelling(null)} title="취소 발령 등록">
        {cancelling && (
          <CancelForm appt={cancelling} empName={empName} typeName={typeName} onCancel={() => setCancelling(null)} onSubmit={async (reason) => {
            const target = cancelling;
            setCancelling(null);
            await act(target.apptId, () => api.cancel(target.apptId, reason), '취소 발령을 등록하지 못했어요');
          }} />
        )}
      </Modal>
    </Card>
  );
}

/** 취소 사유 필수 여부는 법령이 아니라 회사 설정(appointment.cancel_reason_required, 기본 필수, 감사 기록용)이라 서버가 검사한다. */
function CancelForm({ appt, empName, typeName, onSubmit, onCancel }: {
  appt: AppointmentView; empName: (id: number) => string; typeName: (code: string) => string; onSubmit: (reason: string) => Promise<void>; onCancel: () => void;
}) {
  const [reason, setReason] = useState('');
  const submit = (e: FormEvent) => {
    e.preventDefault();
    void onSubmit(reason.trim());
  };
  return (
    <form className="form" onSubmit={submit} noValidate aria-label="취소 발령">
      <p className="muted sm">{empName(appt.empId)} · {appt.effectiveDate} {typeName(appt.apptTypeCode)} 발령(<code>{appt.apptNo}</code>)을 되돌리는 취소 발령을 만들어요. 취소 발령을 확정해야 반영돼요.</p>
      <label className="field">
        <span className="field__label">취소 사유</span>
        <textarea className="input" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={1000} rows={3} />
      </label>
      <p className="muted sm">회사 설정에 따라 취소 사유가 필수일 수 있어요(감사 기록용).</p>
      <div className="form__actions">
        <button type="button" className="glass pill" onClick={onCancel}>닫기</button>
        <button type="submit" className="btn btn--primary">취소 발령 등록</button>
      </div>
    </form>
  );
}

// ---------------------------------------------------------------- 등록·일괄 발령

interface CodeOption { code: string; name: string }

function RegisterCard({ api, employees, search, emps, types, grades, titles, retireReasons, leaveTypes, employmentTypes = [], locations = [], today, empName, onDone }: {
  api: AppointmentApi; employees: EmployeeApi; search: EmployeeSearchApi; emps: EmployeeSummary[]; types: Code[]; grades: CodeOption[]; titles: CodeOption[];
  retireReasons: CodeOption[]; leaveTypes: CodeOption[]; employmentTypes?: (CodeOption & { sysType?: string | null })[]; locations?: CodeOption[];
  today: string; empName: (id: number) => string; onDone: () => void;
}) {
  const [picked, setPicked] = useState<number[]>([]);
  // 입사 처리방식(#446): 신규 입사자 정보로 사원을 함께 만들거나(기본), 인사정보에 이미 등록한 사원을 고른다
  const [hireMode, setHireMode] = useState<'NEW' | 'EXISTING'>('NEW');
  const [hire, setHire] = useState<NewHireInput>(emptyNewHire);
  const [notice, setNotice] = useState<string | null>(null);
  const setH = <K extends keyof NewHireInput>(k: K) => (v: NewHireInput[K]) => setHire((cur) => ({ ...cur, [k]: v }));
  const [type, setType] = useState('');
  const [date, setDate] = useState(today);
  const [depts, setDepts] = useState<FlatDept[]>([]);
  const [deptError, setDeptError] = useState<string | null>(null);
  const [dept, setDept] = useState('');
  const [gradeCode, setGradeCode] = useState('');
  const [titleCode, setTitleCode] = useState('');
  const [leaveStart, setLeaveStart] = useState('');
  const [leaveEnd, setLeaveEnd] = useState('');
  const [leaveTypeCode, setLeaveTypeCode] = useState('');
  const [retireReason, setRetireReason] = useState('');
  const [reason, setReason] = useState('');
  const [confirmNow, setConfirmNow] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // 결과 표시는 제출할 때의 '바로 확정' 값으로 한다(제출 뒤 체크를 바꿔도 결과 문구가 바뀌지 않게)
  const [result, setResult] = useState<{ r: BulkResult; confirmed: boolean } | null>(null);
  const selected = types.find((t) => t.code === type);
  const f = typeFields(selected?.sysType);
  const isHire = selected?.sysType === 'HIRE';
  const isNewHire = isHire && hireMode === 'NEW';
  const hireSysType = employmentTypes.find((c) => c.code === hire.employmentTypeCode)?.sysType ?? null;
  const hireFixedTerm = isFixedTermType(hireSysType);

  useEffect(() => {
    let alive = true;
    employees.orgTree(date).then((tree) => {
      if (!alive) return;
      setDepts(flattenDepts(tree.roots));
      setDeptError(null);
    }, (e: unknown) => {
      if (!alive) return;
      setDepts([]);
      setDeptError(errorOf(e, '발령일 기준 조직을 불러오지 못했어요'));
    });
    return () => { alive = false; };
  }, [date, employees]);

  const submit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!e.currentTarget.checkValidity()) { e.currentTarget.reportValidity(); return; }
    const input: AppointmentInput = {
      apptTypeCode: type, effectiveDate: date, afterDeptId: dept ? Number(dept) : null,
      afterJobGradeCode: gradeCode || null, afterJobTitleCode: titleCode || null, reason,
      leaveStartDate: leaveStart || null, leaveEndDate: leaveEnd || null, retireReasonCode: retireReason || null,
      leaveTypeCode: leaveTypeCode || null,
    };
    if (isNewHire) {
      const err = validateAppointment(input, selected) ?? validateNewHire(hire, input, hireSysType);
      if (err) { setError(err); return; }
      setBusy(true);
      setError(null);
      setResult(null);
      try {
        // 사원(입사예정)과 미확정 입사 발령을 서버가 한 묶음으로 저장한다. 바로 확정이면 이어서 확정한다
        const v = await api.newHire(toNewHireEmployee(hire, date), toAppointmentBody(input, selected?.sysType));
        let msg = `${hire.name.trim()} 신규 입사자를 등록하고 입사 발령(${v.apptNo})을 만들었어요. 확정하면 입사일부터 재직으로 반영돼요`;
        if (confirmNow) {
          try {
            await api.confirm(v.apptId);
            msg = `${hire.name.trim()} 신규 입사자를 등록하고 입사 발령(${v.apptNo})을 확정했어요`;
          } catch (cx2) {
            msg = `${hire.name.trim()} 신규 입사자와 입사 발령(${v.apptNo})은 등록했지만 확정하지 못했어요: ${errorOf(cx2, '확정 실패')}`;
          }
        }
        setNotice(msg);
        setHire(emptyNewHire());
        onDone();
      } catch (ex) {
        setError(errorOf(ex, '신규 입사자를 등록하지 못했어요'));
      } finally {
        setBusy(false);
      }
      return;
    }
    if (picked.length === 0) { setError('발령할 사원을 선택해 주세요'); return; }
    if (picked.length > BULK_MAX) { setError(`한 번에 ${BULK_MAX}명까지 발령할 수 있어요`); return; }
    const err = validateAppointment(input, selected);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const r = await api.bulk(picked, toAppointmentBody(input, selected?.sysType), confirmNow);
      setResult({ r, confirmed: confirmNow });
      // 성공한 사원은 선택을 풀고, 실패한 사원만 남겨 바로 다시 시도할 수 있게 한다
      setPicked(r.items.filter((i) => !i.ok).map((i) => i.empId));
      if (r.succeeded > 0) onDone();
    } catch (ex) {
      setError(errorOf(ex, '발령을 등록하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card i={1}>
      <CardHead title="발령 등록" sub="여러 사원을 고르면 같은 유형·발령일·사유로 한 번에 등록해요. 한 사원이 실패해도 나머지는 등록돼요" />
      <form className="form appt-form" onSubmit={submit} noValidate aria-label="발령 등록">
        {/* #393: 발령일에 재직한 사원만 서버에서 이름·사번·부서로 찾아 여러 명 고른다(50명씩 나눠 받음). */}
        {!isNewHire && (
          <fieldset className="field appt-pick" aria-label="발령 대상 사원">
            <legend className="field__label">대상 사원 ({picked.length}명 선택)</legend>
            <EmployeePicker label="대상 사원" value={picked} onChange={setPicked} employedOn={date} api={search} />
          </fieldset>
        )}
        <label className="field">
          <span className="field__label">발령 유형</span>
          <select className="input" value={type} onChange={(e) => setType(e.target.value)}>
            <option value="">선택</option>
            {types.map((t) => <option key={t.code} value={t.code}>{t.name}</option>)}
          </select>
        </label>
        {isHire && (
          <fieldset className="field" aria-label="입사자">
            <legend className="field__label">입사자</legend>
            <div className="appt-hire-mode" role="radiogroup" aria-label="입사자 선택 방식">
              <label className="appt-pick__all"><input type="radio" name="hire-mode" checked={hireMode === 'NEW'} onChange={() => setHireMode('NEW')} /> 신규 입사자 (사원을 함께 등록)</label>
              <label className="appt-pick__all"><input type="radio" name="hire-mode" checked={hireMode === 'EXISTING'} onChange={() => setHireMode('EXISTING')} /> 이미 등록한 사원</label>
            </div>
          </fieldset>
        )}
        {isNewHire && (
          <fieldset className="field appt-newhire" aria-label="신규 입사자 정보">
            <legend className="field__label">신규 입사자 정보</legend>
            <p className="muted sm">저장하면 입사예정 사원(사번 자동)과 미확정 입사 발령이 함께 만들어져요. 입사일은 발령일이에요.
              확정 전에 발령을 삭제하면 사원도 지워져요. 주민등록번호는 인사정보에서 입력해요.</p>
            <div className="form__row">
              <label className="field"><span className="field__label">성명</span>
                <input className="input" value={hire.name} maxLength={100} autoComplete="off" onChange={(e) => setH('name')(e.target.value)} /></label>
              <label className="field"><span className="field__label">성별</span>
                <select className="input" value={hire.gender} onChange={(e) => setH('gender')(e.target.value as NewHireInput['gender'])}>
                  <option value="">선택</option><option value="M">남</option><option value="F">여</option>
                </select></label>
            </div>
            <div className="form__row">
              <label className="field"><span className="field__label">생년월일</span>
                <DateField value={hire.birthDate} onChange={setH('birthDate')} /></label>
              <label className="field"><span className="field__label">고용형태</span>
                <select className="input" value={hire.employmentTypeCode} onChange={(e) => {
                  const code = e.target.value;
                  // 기간제가 아닌 고용형태로 바꾸면 숨겨지는 계약기간을 비운다(보이지 않는 값을 보내지 않는다)
                  const fixed = isFixedTermType(employmentTypes.find((c) => c.code === code)?.sysType);
                  setHire((cur) => ({ ...cur, employmentTypeCode: code, ...(fixed ? {} : { contractStartDate: '', contractEndDate: '' }) }));
                }}>
                  <option value="">선택</option>
                  {employmentTypes.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
                </select></label>
            </div>
            {hireFixedTerm && (
              <div className="form__row">
                <label className="field"><span className="field__label">계약 시작일</span>
                  <DateField value={hire.contractStartDate} onChange={setH('contractStartDate')} /></label>
                <label className="field"><span className="field__label">계약 종료일</span>
                  <DateField value={hire.contractEndDate} onChange={setH('contractEndDate')} /></label>
              </div>
            )}
            <div className="form__row">
              <label className="field"><span className="field__label">사업장코드</span>
                <input className="input" value={hire.siteCode} maxLength={3} placeholder="S01" autoComplete="off" onChange={(e) => setH('siteCode')(e.target.value)} /></label>
              <label className="field"><span className="field__label">근무지 (선택)</span>
                <select className="input" value={hire.workLocationCode} onChange={(e) => setH('workLocationCode')(e.target.value)}>
                  <option value="">선택 안 함</option>
                  {locations.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
                </select></label>
            </div>
            <label className="field"><span className="field__label">주소</span>
              <input className="input" value={hire.address} maxLength={300} autoComplete="off" onChange={(e) => setH('address')(e.target.value)} /></label>
            <label className="field"><span className="field__label">종사 업무</span>
              <input className="input" value={hire.jobDescription} maxLength={500} autoComplete="off" onChange={(e) => setH('jobDescription')(e.target.value)} /></label>
            <label className="field"><span className="field__label">회사 이메일 (선택)</span>
              <input className="input" type="email" value={hire.workEmail} maxLength={254} placeholder="name@company.example" autoComplete="off" onChange={(e) => setH('workEmail')(e.target.value)} /></label>
          </fieldset>
        )}
        <label className="field">
          <span className="field__label">{isNewHire ? '발령일 (입사일)' : '발령일'}</span>
          <DateField value={date} onChange={(next) => {
            setDate(next);
            setPicked((ids) => ids.filter((id) => {
              const employee = emps.find((item) => item.empId === id);
              return employee !== undefined && isEmployedOn(employee, next);
            }));
            setDept('');
          }} />
        </label>
        {deptError && <p className="badge badge--red" role="alert">{deptError}</p>}
        {f.dept && (
          <label className="field">
            <span className="field__label">발령 부서</span>
            <select className="input" value={dept} onChange={(e) => setDept(e.target.value)}>
              <option value="">선택</option>
              {depts.map((d) => <option key={d.deptId} value={d.deptId}>{'　'.repeat(d.depth)}{d.name}</option>)}
            </select>
          </label>
        )}
        {f.grade && (
          <label className="field">
            <span className="field__label">발령 직급</span>
            <select className="input" value={gradeCode} onChange={(e) => setGradeCode(e.target.value)}>
              <option value="">선택</option>
              {grades.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
            </select>
          </label>
        )}
        {f.title && (
          <label className="field">
            <span className="field__label">발령 직책(비우면 해제)</span>
            <select className="input" value={titleCode} onChange={(e) => setTitleCode(e.target.value)}>
              <option value="">없음(해제)</option>
              {titles.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
            </select>
          </label>
        )}
        {f.leave && (
          <>
            <label className="field">
              <span className="field__label">휴직 유형</span>
              <select className="input" value={leaveTypeCode} onChange={(e) => setLeaveTypeCode(e.target.value)}>
                <option value="">선택</option>
                {leaveTypes.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">휴직 시작일</span>
              <DateField value={leaveStart} onChange={setLeaveStart} />
            </label>
            <label className="field">
              <span className="field__label">휴직 종료 예정일</span>
              <DateField value={leaveEnd} onChange={setLeaveEnd} />
            </label>
          </>
        )}
        {f.retireReason && (
          <label className="field">
            <span className="field__label">퇴직사유</span>
            <select className="input" value={retireReason} onChange={(e) => setRetireReason(e.target.value)}>
              <option value="">선택</option>
              {retireReasons.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
            </select>
          </label>
        )}
        <label className="field">
          <span className="field__label">{reasonLabel(selected)}</span>
          <textarea className="input" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={1000} rows={2} />
        </label>
        <label className="appt-pick__all"><input type="checkbox" checked={confirmNow} onChange={(e) => setConfirmNow(e.target.checked)} /> 등록하면서 바로 확정</label>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <div className="form__actions">
          <button type="submit" className="btn btn--primary" disabled={busy}>{isNewHire ? '신규 입사 발령 등록' : picked.length > 1 ? `${picked.length}명 일괄 발령` : '발령 등록'}</button>
        </div>
      </form>
      {notice && <p className="badge badge--green appt-result" role="status">{notice}</p>}
      {result &&<BulkResultView result={result.r} empName={empName} confirmed={result.confirmed} />}
    </Card>
  );
}

function BulkResultView({ result, empName, confirmed }: { result: BulkResult; empName: (id: number) => string; confirmed: boolean }) {
  return (
    <section className="appt-result rise" style={vars({ i: 0 })} aria-label="발령 결과">
      <p><Badge tone="green">{confirmed ? '등록·확정' : '등록'} {result.succeeded}명</Badge>{' '}{result.failed > 0 && <Badge tone="red">실패 {result.failed}명</Badge>}</p>
      {result.failed > 0 && <p className="muted sm">실패한 사원은 등록·확정이 모두 되돌려졌고, 선택에 남겨 두었어요. 고친 뒤 다시 등록해 주세요.</p>}
      <ul className="appt-result__list">
        {result.items.map((i) => (
          <li key={i.empId} className={i.ok ? 'ok' : 'fail'}>
            <Badge tone={i.ok ? 'green' : 'red'}>{i.ok ? '성공' : '실패'}</Badge> {empName(i.empId)}
            {i.ok && i.appointment ? <span className="muted sm"> · <code>{i.appointment.apptNo}</code></span> : <span className="sm"> · {i.error}</span>}
          </li>
        ))}
      </ul>
    </section>
  );
}
