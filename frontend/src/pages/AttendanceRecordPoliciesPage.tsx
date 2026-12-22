import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { LuPencil, LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, Modal, PageHead } from '../components/ui';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import {
  GPS_ACCURACY_DEFAULT_M, GPS_ACCURACY_MAX_M, GPS_ACCURACY_MIN_M,
  MISSING_PUNCH_LABEL, RECORD_MODE_LABEL, SCHEDULE_NOTICE, recordPolicyApi, validatePolicy,
  type AppliedPolicy, type EndCheck, type MissingPunch, type PolicyCoverageResult, type PolicyRequest, type PolicyVersion, type RecordMode,
  type RecordPolicy, type RecordPolicyApi, type RecordPolicyList, type UncoveredResult,
} from '../api/attendanceRecordPolicies';
import { EMPTY_TARGET_RULE } from '../api/targetRules';
import { canManageRecordPolicies } from '../nav';
import { useData, useStore } from '../state/store';
import { workSummaryBatchApi, type WorkSummaryBatchApi } from '../api/workSummaryBatch';
import { WorkSummaryBatchCard } from './WorkSummaryBatchCard';

/**
 * 시스템관리 > 근태 실적 기준 (#284). 근태 담당자(ATTENDANCE_RECORD_POLICY_ADMIN)만. 서버가 다시 막는다(403).
 * 법인별 정책 여러 개(우선순위·적용 대상·간주/타각)와 기본 정책 하나. 변경은 새 적용 시작일 행으로 남는다.
 * 설정 저장·조회까지이고 일별 실적 판정 반영은 다음 이슈다.
 */
export function AttendanceRecordPoliciesPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManageRecordPolicies(me.permissions)) {
    return (
      <>
        <PageHead title="근태 실적 기준" />
        <Card i={1}>
          <CardHead title="근태 담당자만 볼 수 있어요" sub="근태 실적 기준 관리 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <RecordPolicyManager api={recordPolicyApi} batchApi={workSummaryBatchApi} toast={toast} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const todayText = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());

/** asDefault = 기본 정책 만들기(#310, 대상 조건·우선순위 없음). */
interface Editing { policy: RecordPolicy | null; asDefault: boolean; form: PolicyRequest }
/** 끝내기 창: 적용된 정책은 종료(종료일), 적용 전 정책은 삭제. check = 막힌 점검 결과(안 걸리는 사원 명단). */
interface Ending { policy: RecordPolicy; date: string; reason: string; check: EndCheck | null; error: string | null }

/** 정책이 없는 사원 명단(사번·이름·소속, 앞 50명 + 총 인원). */
function UncoveredList({ u }: { u: UncoveredResult }) {
  return (
    <ul className="record-shadow" aria-label="정책이 없는 사원">
      {u.people.map((x) => <li key={x.empId}>{x.empNo ?? x.empId} {x.name ?? ''} <span className="muted sm">{x.deptName ?? '소속 없음'}</span></li>)}
      {u.count > u.people.length && <li className="muted sm">외 {u.count - u.people.length}명</li>}
    </ul>
  );
}

const blank = (from: string): PolicyRequest => ({
  name: '', priority: 10, target: null, recordMode: 'SCHEDULE', missingPunch: null, lateAuto: false, lateGraceMinutes: 0,
  earlyLeaveAuto: false, earlyLeaveGraceMinutes: 0, mobileGps: false, active: true, effectiveFrom: from, changeReason: null,
});

const fromVersion = (v: PolicyVersion, from: string): PolicyRequest => ({
  name: v.name, priority: v.priority, target: v.target, recordMode: v.recordMode, missingPunch: v.missingPunch, lateAuto: v.lateAuto,
  lateGraceMinutes: v.lateGraceMinutes, earlyLeaveAuto: v.earlyLeaveAuto, earlyLeaveGraceMinutes: v.earlyLeaveGraceMinutes,
  mobileGps: v.mobileGps, active: v.active, effectiveFrom: from, changeReason: null,
  gpsOutsideAllowed: v.gpsOutsideAllowed, gpsAccuracyLimitM: v.gpsAccuracyLimitM, aggregateOnPunch: v.aggregateOnPunch ?? false,
});

const latest = (p: RecordPolicy) => p.current ?? p.versions[p.versions.length - 1];

const personText = (x: { name: string | null; empNo: string | null; empId: number }) =>
  x.name ? `${x.name}(${x.empNo ?? x.empId})` : `사원 ${x.empId}`;

/** 정책별 "조건엔 걸리지만 앞선 정책을 받는 사원" 목록. */
function ShadowList({ coverage }: { coverage: PolicyCoverageResult }) {
  const hit = coverage.policies.filter((p) => p.shadowedCount > 0);
  if (hit.length === 0) return <p className="muted sm">겹치는 사원이 없어요. 모든 사원이 조건에 걸리는 정책 하나만 받아요.</p>;
  return (
    <ul className="record-shadow">
      {hit.map((p) => (
        <li key={p.policyId ?? 'draft'}>
          <b>{p.name}</b> 조건에도 걸리지만 우선순위가 앞선 정책을 받는 사원 {p.shadowedCount}명
          <span className="muted sm"> — {p.shadowed.map((x) => `${personText(x)} → ${x.policyName}`).join(', ')}
            {p.shadowedCount > p.shadowed.length ? ` 외 ${p.shadowedCount - p.shadowed.length}명` : ''}</span>
        </li>
      ))}
    </ul>
  );
}

function summary(v: PolicyVersion) {
  if (v.recordMode === 'SCHEDULE') return RECORD_MODE_LABEL.SCHEDULE;
  const parts = [RECORD_MODE_LABEL.PUNCH, `미타각 ${v.missingPunch ? MISSING_PUNCH_LABEL[v.missingPunch] : '—'}`];
  if (v.lateAuto) parts.push(`지각 자동(${v.lateGraceMinutes}분 허용)`);
  if (v.earlyLeaveAuto) parts.push(`조퇴 자동(${v.earlyLeaveGraceMinutes}분 허용)`);
  if (v.aggregateOnPunch) parts.push('타각 시 바로 집계');
  return parts.join(' · ');
}

/** batchApi 가 있으면 근무 집계 배치 카드(#313)를 함께 보여 준다. */
export function RecordPolicyManager({ api, batchApi, toast }: { api: RecordPolicyApi; batchApi?: WorkSummaryBatchApi; toast: (text: string) => void }) {
  const [data, setData] = useState<RecordPolicyList | null>(null);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [empId, setEmpId] = useState('');
  const [date, setDate] = useState(todayText());
  const [applied, setApplied] = useState<AppliedPolicy | null>(null);
  const [coverage, setCoverage] = useState<PolicyCoverageResult | null>(null);
  const [preview, setPreview] = useState<PolicyCoverageResult | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [uncovered, setUncovered] = useState<UncoveredResult | null>(null);
  const [ending, setEnding] = useState<Ending | null>(null);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  useEffect(() => {
    let alive = true;
    api.list().then((d) => { if (alive) setData(d); }, fail);
    api.coverage?.().then((c) => { if (alive) setCoverage(c); }, () => { if (alive) setCoverage(null); });
    api.uncovered?.().then((u) => { if (alive) setUncovered(u); }, () => { if (alive) setUncovered(null); });
    return () => { alive = false; };
  }, [api, reload, fail]);

  const firstDay = () => {
    const t = data?.today ?? todayText();
    return data?.minEffectiveFrom && data.minEffectiveFrom > t ? data.minEffectiveFrom : t;
  };
  const openNew = () => { setEditing({ policy: null, asDefault: false, form: blank(firstDay()) }); setFormError(null); setPreview(null); };
  const openNewDefault = () => {
    setEditing({ policy: null, asDefault: true, form: { ...blank(firstDay()), name: '기본 정책', priority: null } });
    setFormError(null); setPreview(null);
  };
  const openEdit = (p: RecordPolicy) => { setEditing({ policy: p, asDefault: false, form: fromVersion(latest(p), firstDay()) }); setFormError(null); setPreview(null); };
  const openEnd = (p: RecordPolicy) => setEnding({ policy: p, date: firstDay(), reason: '', check: null, error: null });

  /** 끝내기: 먼저 점검하고, 막히면 이유와 안 걸리는 사원 명단을 보여 준다. */
  const confirmEnd = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!e.currentTarget.reportValidity()) return;
    if (!ending) return;
    const { policy, date: to, reason } = ending;
    const name = latest(policy).name;
    setSaving(true);
    try {
      const check = await api.endCheck(policy.policyId, policy.applied ? to : undefined);
      if (!check.allowed) { setEnding({ ...ending, check, error: check.message }); return; }
      if (policy.applied) await api.end(policy.policyId, to, reason.trim() || null);
      else await api.remove(policy.policyId);
      setEnding(null);
      setReload((n) => n + 1);
      toast(policy.applied ? `${name} 정책을 ${to} 부터 종료했어요` : `${name} 정책을 삭제했어요`);
    } catch (ex) {
      setEnding({ ...ending, check: null, error: errText(ex, '끝내지 못했어요') });
    } finally {
      setSaving(false);
    }
  };
  const close = useCallback(() => setEditing(null), []);
  // 내용을 바꾸면 이전 미리보기는 맞지 않으므로 지운다
  const set = (patch: Partial<PolicyRequest>) => { setPreview(null); setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e)); };
  const appliedNow = (policyId: number | null) => coverage?.policies.find((p) => p.policyId === policyId)?.applied;

  const runPreview = async () => {
    if (!editing || !api.coverage) return;
    const isDef = editing.policy?.defaultPolicy ?? editing.asDefault;
    const form = { ...editing.form, changeReason: editing.form.changeReason?.trim() || null };
    const err = validatePolicy(form, isDef, data?.minEffectiveFrom ?? null);
    if (err) { setFormError(err); return; }
    setPreviewing(true);
    setFormError(null);
    try {
      setPreview(await api.coverage({
        policyId: editing.policy?.policyId ?? null,
        defaultPolicy: editing.policy?.defaultPolicy ?? editing.asDefault,
        draft: form,
      }));
    } catch (ex) {
      setFormError(errText(ex, '미리보기를 불러오지 못했어요'));
    } finally {
      setPreviewing(false);
    }
  };

  const setMode = (m: RecordMode) => set(m === 'SCHEDULE'
    ? { recordMode: m, missingPunch: null, lateAuto: false, lateGraceMinutes: 0, earlyLeaveAuto: false, earlyLeaveGraceMinutes: 0, aggregateOnPunch: false }
    : { recordMode: m, missingPunch: editing?.form.missingPunch ?? 'NEEDS_REVIEW' });

  const submit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!e.currentTarget.reportValidity()) return;
    if (!editing) return;
    const isDefault = editing.policy?.defaultPolicy ?? editing.asDefault;
    const form = { ...editing.form, changeReason: editing.form.changeReason?.trim() || null };
    const err = validatePolicy(form, isDefault, data?.minEffectiveFrom ?? null);
    if (err) { setFormError(err); return; }
    setSaving(true);
    try {
      if (editing.policy) await api.change(editing.policy.policyId, form);
      else if (editing.asDefault) await api.createDefault(form);
      else await api.create(form);
      setEditing(null);
      setReload((n) => n + 1);
      toast(`${form.name.trim()} 정책을 저장했어요`);
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  const lookup = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!e.currentTarget.reportValidity()) return;
    const id = Number(empId);
    if (!Number.isInteger(id) || id <= 0) { toast('사원 ID를 숫자로 넣어 주세요'); return; }
    try { setApplied(await api.applied(id, date || undefined)); } catch (ex) { setApplied(null); fail(ex); }
  };

  const history = (data?.policies ?? []).flatMap((p) => p.versions.map((v) => ({ p, v })))
    .sort((a, b) => (b.v.createdAt ?? '').localeCompare(a.v.createdAt ?? ''));
  const f = editing?.form;
  const isDefault = editing?.policy?.defaultPolicy ?? editing?.asDefault ?? false;

  return (
    <>
      <PageHead
        title="근태 실적 기준"
        sub="일별 근무 실적을 근무일정(간주)으로 만들지 출퇴근 기록(타각)으로 만들지 정해요. 위 정책부터 대상 조건을 보고, 어디에도 안 걸리면 기본 정책을 써요"
        right={<>
          <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
          {data && !data.hasDefault && <button className="btn btn--ghost" onClick={openNewDefault}><LuPlus /> 기본 정책 만들기</button>}
          <button className="btn btn--primary" onClick={openNew}><LuPlus /> 새 정책</button>
        </>}
      />

      {uncovered && uncovered.count > 0 && (
        <Card i={1}>
          <CardHead title={`정책이 없는 사원 ${uncovered.count}명`} sub={`${uncovered.date} 기준 어느 정책에도 안 걸리는 재직 사원이에요. 기본 정책을 만들거나 이 사원들이 걸리는 정책을 추가해 주세요`} />
          <p className="badge badge--red" role="alert">정책이 없는 사원 {uncovered.count}명</p>
          <UncoveredList u={uncovered} />
        </Card>
      )}

      <Card i={1}>
        <CardHead title="정책" sub={data?.minEffectiveFrom ? `근태 마감이 끝난 달이 있어 적용 시작일은 ${data.minEffectiveFrom} 이후로만 고를 수 있어요` : '변경은 고치지 않고 새 적용 시작일로 남아요'} />
        {data === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : (
          <div className="table-wrap">
          <table className="code-table table--cards" aria-label="정책">
            <thead>
              <tr><th>우선순위</th><th>정책명</th><th>실적 방식</th>{coverage && <th className="num">적용 인원</th>}<th className="hide-sm">휴대폰 GPS 타각</th><th className="hide-sm">적용 시작일</th><th /></tr>
            </thead>
            <tbody>
              {data.policies.map((p) => {
                const v = latest(p);
                return (
                  <tr key={p.policyId}>
                    <td className="num" data-label="우선순위">{p.defaultPolicy ? <Badge tone="blue">기본</Badge> : v.priority}</td>
                    <td className="table__main">{v.name} {!v.active && <Badge tone="red">사용 안 함</Badge>}
                      {p.effectiveTo ? <Badge tone="amber">{p.effectiveTo} 부터 종료</Badge> : p.current === null && <Badge>시작 전</Badge>}
                      {!p.defaultPolicy && <span className="muted sm"> {v.target ? '· 대상 조건 있음' : '· 모든 재직 사원'}</span>}</td>
                    <td className="sm" data-label="실적 방식">{summary(v)}</td>
                    {coverage && (() => {
                      const c = coverage.policies.find((x) => x.policyId === p.policyId);
                      return (
                        <td className="num" data-label="적용 인원">{c ? `${c.applied}명` : '—'}
                          {c && c.shadowedCount > 0 && <> <Badge tone="amber">겹침 {c.shadowedCount}명</Badge></>}</td>
                      );
                    })()}
                    <td className="hide-sm" data-label="휴대폰 GPS 타각">{v.mobileGps ? '사용' : '안 씀'}</td>
                    <td className="hide-sm" data-label="적용 시작일">{v.effectiveFrom}</td>
                    <td className="code-table__actions btn-row">
                      {!p.effectiveTo && <>
                        <button className="btn btn--ghost icon-only" onClick={() => openEdit(p)} aria-label={`${v.name} 변경`}><LuPencil /></button>
                        <button className="btn btn--ghost" onClick={() => openEnd(p)} aria-label={`${v.name} ${p.applied ? '종료' : '삭제'}`}>
                          {p.applied ? '종료' : '삭제'}
                        </button>
                      </>}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          </div>
        )}
      </Card>

      {coverage && (
        <Card i={2}>
          <CardHead title="겹치는 사원" sub={`${coverage.date} 기준 재직 ${coverage.employees}명. 두 정책 이상에 걸리면 우선순위가 앞선 정책 하나만 받아요`} />
          {coverage.uncovered > 0 && <p className="badge badge--red" role="alert">어떤 정책도 받지 못하는 사원이 {coverage.uncovered}명 있어요</p>}
          <ShadowList coverage={coverage} />
        </Card>
      )}

      {batchApi && <WorkSummaryBatchCard api={batchApi} toast={toast} />}

      <Card i={2}>
        <CardHead title="직원별 적용 정책 확인" sub="기준일에 그 사원에게 적용되는 정책을 보여 줘요" />
        <form className="form btn-row" onSubmit={(e) => void lookup(e)} noValidate>
          <input className="input" inputMode="numeric" aria-label="사원 ID" placeholder="사원 ID" value={empId} onChange={(e) => setEmpId(e.target.value)} />
          <DateField aria-label="기준일" value={date} onChange={setDate} />
          <button type="submit" className="btn btn--ghost">확인</button>
        </form>
        {applied && (
          <p role="status">
            {applied.version
              ? <>{applied.date} 사원 {applied.empId}: <b>{applied.version.name}</b>{applied.defaultPolicy && ' (어느 정책에도 안 걸려 기본 정책)'} — {summary(applied.version)}</>
              : <>{applied.date} 사원 {applied.empId}: <b>적용 정책 없음</b> (어느 정책에도 안 걸리고 기본 정책도 없어요)</>}
          </p>
        )}
      </Card>

      <Card i={3}>
        <CardHead title="변경 기록" sub="최근 것부터" />
        {history.length === 0 ? (
          <p className="muted code-empty">변경 기록이 없어요</p>
        ) : (
          <div className="table-wrap">
          <table className="code-table table--cards" aria-label="변경 기록">
            <thead><tr><th>변경 시각</th><th>정책</th><th>적용 시작일</th><th>내용</th><th className="hide-sm">변경자·사유</th></tr></thead>
            <tbody>
              {history.map(({ p, v }) => (
                <tr key={`${p.policyId}-${v.effectiveFrom}`}>
                  <td className="sm" data-label="변경 시각">{v.createdAt ? v.createdAt.replace('T', ' ').slice(0, 16) : '—'}</td>
                  <td data-label="정책">{v.name}</td>
                  <td data-label="적용 시작일">{v.effectiveFrom}</td>
                  <td className="sm" data-label="내용">{v.active ? summary(v) : '사용 안 함'}</td>
                  <td className="hide-sm sm" data-label="변경자·사유">{v.createdBy}{v.changeReason ? ` · ${v.changeReason}` : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
        )}
      </Card>

      <Modal open={ending !== null} onClose={() => setEnding(null)} title={ending?.policy.applied ? '정책 종료' : '정책 삭제'}>
        {ending && (
          <form className="form" onSubmit={(e) => void confirmEnd(e)} noValidate>
            <p className="sm">
              {ending.policy.applied
                ? `${latest(ending.policy).name} 정책은 이미 적용된 적이 있어 지우지 않고 종료일부터 적용을 멈춰요. 그 전 기록과 판정은 그대로예요.`
                : `${latest(ending.policy).name} 정책은 아직 적용 전이라 완전히 지워요. 삭제 사실은 기록에 남아요.`}
            </p>
            {ending.policy.applied && (
              <>
                <label className="field">
                  <span className="field__label">종료일 (이 날부터 적용 안 함{data?.minEffectiveFrom ? `, ${data.minEffectiveFrom} 이후` : ''})</span>
                  <DateField aria-label="종료일" value={ending.date}
                    onChange={(v) => setEnding({ ...ending, date: v, check: null, error: null })} />
                </label>
                <label className="field">
                  <span className="field__label">종료 사유 (선택)</span>
                  <input className="input" aria-label="종료 사유" value={ending.reason} onChange={(e) => setEnding({ ...ending, reason: e.target.value })} />
                </label>
              </>
            )}
            {ending.error && <p className="badge badge--red" role="alert">{ending.error}</p>}
            {ending.check && ending.check.uncovered.count > 0 && <UncoveredList u={ending.check.uncovered} />}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEnding(null)}>취소</button>
              <button type="submit" className="btn btn--primary" disabled={saving}>{ending.policy.applied ? '종료' : '삭제'}</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={editing !== null} onClose={close} title={editing?.policy ? '정책 변경(새 적용 시작일)' : editing?.asDefault ? '기본 정책 만들기' : '새 정책'}>
        {f && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate>
            <label className="field">
              <span className="field__label">정책명</span>
              <input className="input" aria-label="정책명" value={f.name} onChange={(e) => set({ name: e.target.value })} />
            </label>
            {!isDefault && (
              <>
                <label className="field">
                  <span className="field__label">우선순위 (작을수록 먼저 봐요, 1~9999)</span>
                  <input className="input" inputMode="numeric" aria-label="우선순위" value={f.priority ?? ''}
                    onChange={(e) => set({ priority: e.target.value === '' ? null : Number(e.target.value) })} />
                </label>
                <label className="field">
                  <input type="checkbox" aria-label="적용 대상 조건 사용" checked={f.target !== null}
                    onChange={(e) => set({ target: e.target.checked ? EMPTY_TARGET_RULE : null })} />
                  <span className="field__label">적용 대상 조건 (끄면 모든 재직 사원, 사업장은 조건 항목으로 골라요)</span>
                </label>
                {f.target && <TargetRuleEditor value={f.target} onChange={(t) => set({ target: t })} date={f.effectiveFrom || todayText()} />}
              </>
            )}
            <label className="field">
              <span className="field__label">실적 방식</span>
              <select className="input" aria-label="실적 방식" value={f.recordMode} onChange={(e) => setMode(e.target.value as RecordMode)}>
                {(Object.keys(RECORD_MODE_LABEL) as RecordMode[]).map((m) => <option key={m} value={m}>{RECORD_MODE_LABEL[m]}</option>)}
              </select>
            </label>
            {f.recordMode === 'SCHEDULE' ? (
              <p className="badge badge--blue" role="note">{SCHEDULE_NOTICE}</p>
            ) : (
              <>
                <label className="field">
                  <span className="field__label">미타각 처리 (출근 기록이 없는 소정근로일)</span>
                  <select className="input" aria-label="미타각 처리" value={f.missingPunch ?? ''} onChange={(e) => set({ missingPunch: e.target.value as MissingPunch })}>
                    {(Object.keys(MISSING_PUNCH_LABEL) as MissingPunch[]).map((m) => <option key={m} value={m}>{MISSING_PUNCH_LABEL[m]}</option>)}
                  </select>
                </label>
                <label className="field">
                  <input type="checkbox" aria-label="지각 자동 판정" checked={f.lateAuto} onChange={(e) => set({ lateAuto: e.target.checked, lateGraceMinutes: 0 })} />
                  <span className="field__label">지각 자동 판정</span>
                </label>
                {f.lateAuto && (
                  <input className="input" inputMode="numeric" aria-label="지각 허용 분" value={f.lateGraceMinutes}
                    onChange={(e) => set({ lateGraceMinutes: Number(e.target.value) })} />
                )}
                <label className="field">
                  <input type="checkbox" aria-label="조퇴 자동 판정" checked={f.earlyLeaveAuto} onChange={(e) => set({ earlyLeaveAuto: e.target.checked, earlyLeaveGraceMinutes: 0 })} />
                  <span className="field__label">조퇴 자동 판정</span>
                </label>
                {f.earlyLeaveAuto && (
                  <input className="input" inputMode="numeric" aria-label="조퇴 허용 분" value={f.earlyLeaveGraceMinutes}
                    onChange={(e) => set({ earlyLeaveGraceMinutes: Number(e.target.value) })} />
                )}
                <label className="field">
                  <input type="checkbox" aria-label="타각 시 바로 개인 집계" checked={f.aggregateOnPunch ?? false}
                    onChange={(e) => set({ aggregateOnPunch: e.target.checked })} />
                  <span className="field__label">타각 시 바로 개인 집계 (출근·퇴근을 찍으면 그 사원의 그날 근무 집계를 바로 다시 계산해요)</span>
                </label>
              </>
            )}
            <label className="field">
              <input type="checkbox" aria-label="휴대폰 GPS 타각 사용" checked={f.mobileGps} onChange={(e) => set({ mobileGps: e.target.checked })} />
              <span className="field__label">휴대폰 브라우저 GPS 타각 사용 (웹(PC) GPS 는 쓰지 않아요)</span>
            </label>
            {f.mobileGps && f.recordMode === 'PUNCH' && (
              <>
                <label className="field">
                  <input type="checkbox" aria-label="사업장 반경 밖 기록 허용" checked={f.gpsOutsideAllowed ?? true}
                    onChange={(e) => set({ gpsOutsideAllowed: e.target.checked })} />
                  <span className="field__label">사업장 반경 밖 기록 허용 (허용하면 기록하고 관리자 확인 대상으로 둬요)</span>
                </label>
                <label className="field">
                  <span className="field__label">위치 정확도 기준(m, {GPS_ACCURACY_MIN_M}~{GPS_ACCURACY_MAX_M}) — 이보다 나쁘면 다시 측정을 안내해요</span>
                  <input className="input" inputMode="numeric" aria-label="위치 정확도 기준" value={f.gpsAccuracyLimitM ?? GPS_ACCURACY_DEFAULT_M}
                    onChange={(e) => set({ gpsAccuracyLimitM: Number(e.target.value) })} />
                </label>
                <p className="muted sm">사업장 좌표·반경은 시스템관리 › 사업장 좌표·반경에서 정해요.</p>
              </>
            )}
            {f.mobileGps && f.recordMode !== 'PUNCH' && <p className="muted sm">휴대폰 GPS 타각은 타각 정책에서만 쓰여요.</p>}
            {!isDefault && (
              <label className="field">
                <input type="checkbox" aria-label="사용" checked={f.active} onChange={(e) => set({ active: e.target.checked })} />
                <span className="field__label">사용 (끄면 적용 시작일부터 이 정책을 쓰지 않아요)</span>
              </label>
            )}
            <label className="field">
              <span className="field__label">적용 시작일{data?.minEffectiveFrom ? ` (${data.minEffectiveFrom} 이후)` : ''}</span>
              {/* min 을 주면 DateField 가 이른 날짜를 받지 않아 아래 검증 안내가 안 나온다 → 검증은 화면(validatePolicy)에 맡긴다 */}
              <DateField aria-label="적용 시작일" value={f.effectiveFrom}
                onChange={(v) => set({ effectiveFrom: v })} />
            </label>
            <label className="field">
              <span className="field__label">변경 사유 (선택)</span>
              <input className="input" aria-label="변경 사유" value={f.changeReason ?? ''} onChange={(e) => set({ changeReason: e.target.value })} />
            </label>
            {api.coverage && (
              <div className="record-preview">
                <button type="button" className="btn btn--ghost" disabled={previewing} onClick={() => void runPreview()}>
                  {previewing ? '계산 중…' : '저장 전 적용 인원 미리보기'}
                </button>
                {preview && (() => {
                  const mine = preview.policies.find((p) => p.draft);
                  const changed = preview.policies.filter((p) => !p.draft && appliedNow(p.policyId) !== undefined && appliedNow(p.policyId) !== p.applied);
                  return (
                    <div role="status">
                      {preview.warnings.map((w) => <p key={w} className="badge badge--amber" role="note">{w}</p>)}
                      {mine
                        ? <p>{preview.date} 기준 이 정책을 받는 사원 <b>{mine.applied}명</b> (조건에 걸리는 사원 {mine.matched}명)</p>
                        : <p className="muted sm">이 내용이면 {preview.date}에 이 정책을 쓰지 않아요</p>}
                      {changed.length > 0 && (
                        <p className="sm">다른 정책 인원 변화: {changed.map((p) => `${p.name} ${appliedNow(p.policyId)}명 → ${p.applied}명`).join(', ')}</p>
                      )}
                      <ShadowList coverage={{ ...preview, policies: preview.policies.filter((p) => p.draft) }} />
                    </div>
                  );
                })()}
              </div>
            )}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={close}>취소</button>
              <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
            </div>
          </form>
        )}
      </Modal>
    </>
  );
}
