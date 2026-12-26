// 운영자 콘솔 (#176, docs/saas-design.md 2장). 주소 /ops 로 들어온다. 고객사 로그인 화면·세션과 따로다.
// 운영자 로그인(비밀번호 + 인증 앱 코드), 고객사 목록, 고객사 상세·상태 변경·모듈 켜기/끄기(#177), 운영자 작업 감사 기록.
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { ApiError } from '../api/types';
import {
  OPS_ACTION_LABEL, TENANT_STATUS_LABEL, TRIAL_STATUS_LABEL, validateOpsLogin, validateStatusChange,
  type OpsApi, type OpsAuditEntry, type OpsDemoRebuildResult, type OpsExportCreated, type OpsTenantDetail, type OpsTenantRow,
  type OpsModuleTermination, type OpsTermination, type OpsTrialApplication,
  type SettableTenantStatus, type TenantStatus,
} from '../api/ops';
import { MODULES, MODULE_OPTIONS } from '../nav';
import { Actions, DateField, ToggleLine } from '../components/ui';
import { DefaultLoginBackgroundCard } from '../components/BackgroundPhoto';
import { ModulePolicyTable } from './OpsModulePolicies';

const day = (iso: string | null) => (iso ? iso.slice(0, 10) : '-');
const time = (iso: string) => iso.slice(0, 19).replace('T', ' ');

function OpsLogin({ api, onLogin }: { api: OpsApi; onLogin: (id: string) => void }) {
  const [loginId, setLoginId] = useState('');
  const [password, setPassword] = useState('');
  const [totpCode, setTotpCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const err = validateOpsLogin(loginId, password, totpCode);
    if (err) { setError(err); return; }
    setBusy(true);
    try {
      const me = await api.login(loginId.trim(), password, totpCode.trim());
      onLogin(me.loginId);
    } catch (ex) {
      setError(ex instanceof ApiError ? ex.message : '로그인하지 못했어요');
      setTotpCode('');
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="ops-login">
      <h1>Glass HR 운영자 콘솔</h1>
      <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="운영자 로그인">
        <label className="field">
          <span className="field__label">운영자 아이디</span>
          <input className="input" aria-label="운영자 아이디" autoComplete="username" value={loginId}
            onChange={(e) => setLoginId(e.target.value)} />
        </label>
        <label className="field">
          <span className="field__label">비밀번호</span>
          <input className="input" type="password" aria-label="비밀번호" autoComplete="current-password" value={password}
            onChange={(e) => setPassword(e.target.value)} />
        </label>
        <label className="field">
          <span className="field__label">인증 앱 코드 (6자리)</span>
          <input className="input" aria-label="인증 코드" inputMode="numeric" autoComplete="one-time-code" maxLength={6}
            value={totpCode} onChange={(e) => setTotpCode(e.target.value)} />
        </label>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <button className="btn" type="submit" disabled={busy}>로그인</button>
      </form>
    </main>
  );
}

const MODULE_LABEL: Record<string, string> = Object.fromEntries(MODULES.map((m) => [m.id, m.label]));
const OPTION_LABEL: Record<string, string> = Object.fromEntries(MODULE_OPTIONS.map((o) => [o.key, o.label]));

/** 고객사 상세 (#177): 법인·사원 수·최근 로그인, 상태 변경(사유 필수), 모듈 켜기/끄기. */
function TenantDetail({ api, tenantId, onClose, onFail }: {
  api: OpsApi; tenantId: string; onClose: () => void; onFail: (ex: unknown) => void;
}) {
  const [d, setD] = useState<OpsTenantDetail | null>(null);
  const [next, setNext] = useState<SettableTenantStatus>('SUSPENDED');
  const [reason, setReason] = useState('');
  const [trialEnd, setTrialEnd] = useState('');
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [ending, setEnding] = useState<string | null>(null);

  const load = useCallback(() => api.tenant(tenantId).then(setD, onFail), [api, tenantId, onFail]);
  useEffect(() => { void load(); }, [load]);

  const run = async (work: () => Promise<unknown>, done: string) => {
    setBusy(true);
    setMsg(null);
    try {
      await work();
      setMsg(done);
      await load();
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '저장하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  if (d === null) return <p className="muted">불러오는 중…</p>;

  const submitStatus = (e: FormEvent) => {
    e.preventDefault();
    const err = validateStatusChange(d.status, next, reason, trialEnd);
    if (err) { setMsg(err); return; }
    void run(() => api.changeStatus(d.tenantId, next, reason.trim(), next === 'TRIAL' ? `${trialEnd}T23:59:59` : null)
      .then(() => setReason('')), '상태를 바꿨어요');
  };

  return (
    <section aria-label="고객사 상세">
      <header className="ops-console__head">
        <h2>{d.tenantName} <span className="muted sm">{d.tenantId} · {d.slug}</span></h2>
        <button className="btn btn--ghost" onClick={onClose}>목록으로</button>
      </header>
      <p>
        상태 <strong>{TENANT_STATUS_LABEL[d.status] ?? d.status}</strong>
        {d.status === 'TRIAL' && <> (체험 종료 {day(d.trialEndsAt)})</>}
        {' · '}사원 {d.employeeCount}명 · 최근 로그인 {d.lastLoginAt ? time(d.lastLoginAt) : '-'}
      </p>
      {msg && <p className="badge" role="status">{msg}</p>}

      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="법인 목록">
          <thead><tr><th>법인</th><th>이름</th><th>사용</th><th>사원 수</th></tr></thead>
          <tbody>
            {d.enters.map((c) => (
              <tr key={c.enterCd}>
                <td data-label="법인">{c.enterCd}</td><td className="table__main">{c.enterName}</td>
                <td data-label="사용">{c.active ? '사용' : '중지'}</td><td data-label="사원 수">{c.employeeCount}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h3>상태 변경</h3>
      {d.status === 'TERMINATED' ? (
        <p className="muted">해지된 고객사는 상태를 바꿀 수 없어요.</p>
      ) : (
        <form className="form" onSubmit={submitStatus} aria-label="상태 변경">
          <label className="field">
            <span className="field__label">새 상태</span>
            <select className="input" aria-label="새 상태" value={next}
              onChange={(e) => setNext(e.target.value as SettableTenantStatus)}>
              {SETTABLE.map((s) => <option key={s} value={s}>{TENANT_STATUS_LABEL[s]}</option>)}
            </select>
          </label>
          {next === 'TRIAL' && (
            <label className="field">
              <span className="field__label">체험 종료일</span>
              <DateField aria-label="체험 종료일" value={trialEnd} onChange={setTrialEnd} />
            </label>
          )}
          <label className="field">
            <span className="field__label">사유 (필수)</span>
            <input className="input" aria-label="사유" maxLength={150} value={reason}
              onChange={(e) => setReason(e.target.value)} />
          </label>
          <p className="muted sm">해지는 데이터 내보내기·파기 절차로만 할 수 있어요.</p>
          <Actions primary={<button className="btn" type="submit" disabled={busy}>상태 바꾸기</button>} />
        </form>
      )}

      <h3>모듈</h3>
      <div className="table-wrap">
      <table className="code-table table--cards" aria-label="모듈 목록">
        <thead><tr><th>모듈</th><th>상태</th><th>기간</th><th /></tr></thead>
        <tbody>
          {d.modules.map((m) => (
            <tr key={m.moduleId}>
              <td className="table__main">{MODULE_LABEL[m.moduleId] ?? m.moduleId}{m.required && <span className="muted sm"> (필수)</span>}</td>
              <td data-label="상태">{m.enabled ? '켜짐' : '꺼짐'}</td>
              <td data-label="기간">{m.startedAt ?? '-'} ~ {m.endsAt ?? ''}</td>
              <td className="code-table__actions btn-row">
                {!m.required && m.enabled && (
                  <button className="btn btn--ghost" disabled={busy} onClick={() => setEnding(m.moduleId)}>해지 예약</button>
                )}
                {!m.required && (
                  <button className="btn btn--ghost" disabled={busy}
                    onClick={() => void run(() => api.setModule(d.tenantId, m.moduleId, !m.enabled,
                      m.enabled ? m.startedAt : null, m.enabled ? m.endsAt : null),
                    m.enabled ? '모듈을 껐어요' : '모듈을 켰어요')}>
                    {m.enabled ? '끄기' : '켜기'}
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      </div>
      {ending && (
        <ModuleEndPanel key={ending} api={api} tenantId={d.tenantId} moduleId={ending} onFail={onFail}
          onClose={() => setEnding(null)} onChanged={() => void load()} />
      )}

      <h3>모듈 옵션</h3>
      <div className="table-wrap">
      <table className="code-table table--cards" aria-label="모듈 옵션 목록">
        <thead><tr><th>옵션</th><th>모듈</th><th>상태</th><th>기간</th><th /></tr></thead>
        <tbody>
          {d.options.map((o) => (
            <tr key={o.optionKey}>
              <td className="table__main">{OPTION_LABEL[o.optionKey] ?? o.optionKey}</td>
              <td data-label="모듈">{MODULE_LABEL[o.moduleId] ?? o.moduleId}</td>
              <td data-label="상태">
                {o.enabled ? '켜짐' : '꺼짐'}
                {o.enabled && !d.modules.some((m) => m.moduleId === o.moduleId && m.enabled) && (
                  <span className="muted sm"> (모듈이 꺼져 있어 쓰지 못함)</span>
                )}
              </td>
              <td data-label="기간">{o.startedAt ?? '-'} ~ {o.endsAt ?? ''}</td>
              <td className="code-table__actions btn-row">
                <button className="btn btn--ghost" disabled={busy}
                  onClick={() => void run(() => api.setOption(d.tenantId, o.optionKey, !o.enabled,
                    o.enabled ? o.startedAt : null, o.enabled ? o.endsAt : null),
                  o.enabled ? '옵션을 껐어요' : '옵션을 켰어요')}>
                  {o.enabled ? '끄기' : '켜기'}
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      </div>
      <h3>모듈 정책</h3>
      <ModulePolicyTable api={api} tenantId={d.tenantId} onFail={onFail} />
      <DemoData api={api} tenantId={d.tenantId} status={d.status} onFail={onFail} />
      <DemoRebuild api={api} tenantId={d.tenantId} enters={d.enters} onFail={onFail} />
      <Termination api={api} tenantId={d.tenantId} onChanged={() => void load()} onFail={onFail} />
    </section>
  );
}

/**
 * 모듈 하나 해지 예약 (#429): 종료일 지정·변경·취소(종료일 전까지, 사유 필수). 진행 중 작업(건수만)이 있으면
 * 경고하고 '알고 진행'을 골라야 저장한다. 종료일 다음 날부터 읽기 전용(#428)·꺼짐은 서버가 정한다.
 */
function ModuleEndPanel({ api, tenantId, moduleId, onClose, onChanged, onFail }: {
  api: OpsApi; tenantId: string; moduleId: string; onClose: () => void; onChanged: () => void; onFail: (ex: unknown) => void;
}) {
  const [t, setT] = useState<OpsModuleTermination | null>(null);
  const [endsAt, setEndsAt] = useState('');
  const [reason, setReason] = useState('');
  const [ack, setAck] = useState(false);
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const show = useCallback((r: OpsModuleTermination) => { setT(r); setEndsAt(r.endsAt ?? ''); }, []);
  useEffect(() => {
    api.moduleTermination(tenantId, moduleId).then(show, (ex: unknown) => {
      if (ex instanceof ApiError && ex.status !== 401) setMsg(ex.message); else onFail(ex);
    });
  }, [api, tenantId, moduleId, show, onFail]);

  const run = async (work: () => Promise<OpsModuleTermination>, done: string) => {
    if (!reason.trim()) { setMsg('사유를 입력해 주세요'); return; }
    setBusy(true);
    setMsg(null);
    try {
      show(await work());
      setReason('');
      setAck(false);
      setMsg(done);
      onChanged();
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '저장하지 못했어요');
      // 그사이 진행 중 작업이 생겼을 수 있어 건수를 다시 읽는다.
      if (ex instanceof ApiError && ex.status === 409) void api.moduleTermination(tenantId, moduleId).then(setT, () => undefined);
    } finally {
      setBusy(false);
    }
  };

  const label = MODULE_LABEL[moduleId] ?? moduleId;
  const pending = t?.pending.filter((p) => p.count > 0) ?? [];
  return (
    <section className="form" aria-label="모듈 해지 예약">
      <h3>{label} 해지 예약</h3>
      {t === null ? <p className="muted">{msg ?? '불러오는 중…'}</p> : (
        <>
          <p>
            {t.endsAt ? <>종료 예정 <strong>{t.endsAt}</strong></> : '해지 예약 없음'}
            {' · '}읽기 전용 기간 {t.readOnlyDays}일{t.readOnlyUntil && <> ({t.readOnlyUntil}까지 조회만)</>}
          </p>
          {(t.warnings ?? []).map((w) => (
            <div key={w} className="badge badge--amber" role="alert" aria-label="해지 경고">{w}</div>
          ))}
          {pending.length > 0 ? (
            <div className="badge badge--amber" role="alert" aria-label="진행 중 작업">
              진행 중인 작업이 있어요: {pending.map((p) => `${p.label} ${p.count}건`).join(', ')}.
              {' '}고객사가 종료일 전에 끝내도록 안내해 주세요.
            </div>
          ) : <p className="muted sm">진행 중인 작업이 없어요.</p>}
          <label className="field">
            <span className="field__label">종료일 (이날까지 사용)</span>
            <DateField aria-label="종료일" value={endsAt} onChange={setEndsAt} />
          </label>
          <label className="field">
            <span className="field__label">사유 (필수)</span>
            <input className="input" aria-label="해지 예약 사유" maxLength={150} value={reason}
              onChange={(e) => setReason(e.target.value)} />
          </label>
          {pending.length > 0 && (
            <label className="field field--check">
              <input type="checkbox" aria-label="알고 진행" checked={ack} onChange={(e) => setAck(e.target.checked)} />
              <span>진행 중인 작업이 있는 것을 알고 진행해요</span>
            </label>
          )}
          {msg && <p className="badge" role="status">{msg}</p>}
          <Actions primary={
            <button className="btn" disabled={busy || !endsAt || (pending.length > 0 && !ack)}
              onClick={() => void run(() => api.scheduleModuleEnd(tenantId, moduleId, endsAt, reason.trim(), ack),
                t.endsAt ? '종료일을 바꿨어요' : '해지를 예약했어요')}>
              {t.endsAt ? '종료일 바꾸기' : '해지 예약'}
            </button>
          }>
            <button className="btn btn--ghost" onClick={onClose}>닫기</button>
            {t.endsAt && (
              <button className="btn btn--ghost" disabled={busy}
                onClick={() => void run(() => api.cancelModuleEnd(tenantId, moduleId, reason.trim()), '해지 예약을 취소했어요')}>
                예약 취소
              </button>
            )}
          </Actions>
        </>
      )}
    </section>
  );
}

/**
 * 계약 해지·데이터 내보내기·파기 확인서 (#181). 내보내기 암호와 1회용 링크는 만든 직후 한 번만 보여 준다
 * (암호는 링크와 다른 경로로 고객사에 전달). 파기는 보관 기간이 지나고 고객사가 내려받은 뒤 매일 작업이 한다.
 */
function Termination({ api, tenantId, onChanged, onFail }: {
  api: OpsApi; tenantId: string; onChanged: () => void; onFail: (ex: unknown) => void;
}) {
  const [t, setT] = useState<OpsTermination | null>(null);
  const [reason, setReason] = useState('');
  const [includeRrn, setIncludeRrn] = useState(false);
  const [created, setCreated] = useState<OpsExportCreated | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const load = useCallback(() => api.termination(tenantId).then(setT, onFail), [api, tenantId, onFail]);
  useEffect(() => { void load(); }, [load]);
  if (t === null) return null;

  const run = async (work: () => Promise<unknown>) => {
    setBusy(true);
    setMsg(null);
    try {
      await work();
      await load();
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '처리하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  const terminate = (e: FormEvent) => {
    e.preventDefault();
    if (!reason.trim()) { setMsg('해지 사유를 입력해 주세요'); return; }
    if (!window.confirm('계약을 해지할까요? 고객사 사용자는 바로 쓸 수 없게 되고 되돌릴 수 없어요.')) return;
    void run(async () => {
      await api.terminate(tenantId, reason.trim());
      setReason('');
      setMsg('해지했어요');
      onChanged();
    });
  };

  const createExport = () => {
    if (includeRrn && !window.confirm('주민등록번호를 풀어서 넣을까요? 이 선택은 감사 기록에 남아요.')) return;
    void run(async () => setCreated(await api.createExport(tenantId, includeRrn)));
  };

  const c = t.certificate;
  return (
    <section aria-label="해지와 데이터 파기">
      <h3>계약 해지 · 데이터 반환과 파기</h3>
      {msg && <p className="badge" role="status">{msg}</p>}
      {t.status !== 'TERMINATED' ? (
        <form className="form" onSubmit={terminate} noValidate aria-label="계약 해지">
          <label className="field">
            <span className="field__label">해지 사유 (필수)</span>
            <input className="input" aria-label="해지 사유" maxLength={150} value={reason}
              onChange={(e) => setReason(e.target.value)} />
          </label>
          <button className="btn btn--ghost" type="submit" disabled={busy}>계약 해지</button>
        </form>
      ) : (
        <>
          <p>
            해지 {t.terminatedAt ? time(t.terminatedAt) : '-'} · 보관 {t.retentionDays}일
            {' · '}파기 가능 {t.destroyAfter ? time(t.destroyAfter) : '-'}
            {' · '}{t.destroyedAt ? `파기 ${time(t.destroyedAt)}`
              : t.exportDownloaded ? '고객사 내려받음' : '고객사가 내려받아야 파기할 수 있어요(근로기준법 제42조 보존 서류)'}
          </p>
          {!t.destroyedAt && (
            <div className="form">
              <ToggleLine checked={includeRrn} onChange={setIncludeRrn} label="주민등록번호 포함">주민등록번호를 풀어서 넣기 (감사 기록에 남음)</ToggleLine>
              <button className="btn" disabled={busy} onClick={createExport}>내보내기 파일 만들기</button>
            </div>
          )}
          {created && (
            <div className="badge" role="status" aria-label="내보내기 링크">
              <p>아래 링크와 암호는 지금 한 번만 보여요. 암호는 링크와 다른 경로로 전달하세요.</p>
              <p>링크 (1회, {time(created.expiresAt)}까지): <code>{window.location.origin}{created.downloadPath}</code></p>
              <p>암호: <code>{created.password}</code></p>
            </div>
          )}
          {t.exports.length > 0 && (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="내보내기 기록">
                <thead><tr><th>번호</th><th>만든 시각</th><th>주민번호</th><th>행·첨부</th><th>내려받음</th></tr></thead>
                <tbody>
                  {t.exports.map((x) => (
                    <tr key={x.exportId}>
                      <td data-label="번호">{x.exportId}</td><td className="table__main">{time(x.createdAt)} ({x.createdBy})</td>
                      <td data-label="주민번호">{x.includeRrn ? '포함' : '미포함'}</td><td data-label="행·첨부">{x.rowCount}행 · {x.attachCount}건</td>
                      <td data-label="내려받음">{x.downloadedAt ? time(x.downloadedAt) : x.fileAvailable ? `대기 (${time(x.expiresAt)}까지)` : '만료'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
      {c && (
        <section aria-label="파기 확인서">
          <h4>파기 확인서</h4>
          <p>
            {c.tenantName} ({c.tenantId}) · 법인 {c.enterCds.join(', ') || '-'} · 파기 {time(c.destroyedAt)}
            {' · '}총 {c.totalRows}건 · 주민번호 키 {c.keyDestroyed ? '파기' : '없음'} · 처리 {c.destroyedBy}
          </p>
          <div className="table-wrap">
            <table className="code-table table--fill" aria-label="테이블별 삭제 건수">
              <thead><tr><th>테이블</th><th>건수</th></tr></thead>
              <tbody>
                {Object.entries(c.tableCounts).map(([k, v]) => <tr key={k}><td>{k}</td><td>{v}</td></tr>)}
              </tbody>
            </table>
          </div>
          <p className="muted sm">{c.backupNotice}</p>
        </section>
      )}
    </section>
  );
}

const SETTABLE: SettableTenantStatus[] = ['ACTIVE', 'TRIAL', 'SUSPENDED'];

/**
 * 데모 데이터 지우기 (#178). 체험 고객사를 정식 전환(ACTIVE)한 뒤 예시 사원·조직·출퇴근을 정리한다.
 * 데모 데이터가 남아 있을 때만 보인다.
 */
function DemoData({ api, tenantId, status, onFail }: {
  api: OpsApi; tenantId: string; status: TenantStatus; onFail: (ex: unknown) => void;
}) {
  const [present, setPresent] = useState<boolean | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => { api.demoData(tenantId).then((d) => setPresent(d.present), onFail); }, [api, tenantId, onFail]);
  // 지운 뒤에도 결과 문구는 보인다
  if (!present && !msg) return null;

  const clear = async () => {
    if (!window.confirm('데모 사원·조직·출퇴근 데이터를 지울까요? 되돌릴 수 없어요.')) return;
    setBusy(true);
    setMsg(null);
    try {
      const r = await api.clearDemo(tenantId);
      setMsg(`데모 사원 ${r.removedEmployees}명과 예시 조직을 지웠어요`);
      setPresent(false);
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '지우지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  return (
    <section aria-label="데모 데이터">
      <h3>데모 데이터</h3>
      {present && (
        <p className="muted sm">
          체험용 예시 사원·조직·출퇴근 기록이 남아 있어요.
          {status === 'TRIAL' && ' 정식 전환(계약 중)으로 바꾼 뒤 지우는 것을 권해요.'}
        </p>
      )}
      {msg && <p className="badge" role="status">{msg}</p>}
      {present && <button className="btn btn--ghost" disabled={busy} onClick={() => void clear()}>데모 데이터 지우기</button>}
    </section>
  );
}

/**
 * 데모 데이터 다시 만들기(데모 서버 전용). 사원·조직·출퇴근·급여 차수 등을 지우고 연도+순번 사번의 데모 사원과 발령·가족·
 * 급여 정보·출퇴근·신청서 양식을 넣는다. 공휴일·공통코드·설정·메뉴·역할·admin 계정은 남는다. 확인 문구를 직접 쳐야 한다.
 */
function DemoRebuild({ api, tenantId, enters, onFail }: {
  api: OpsApi; tenantId: string; enters: OpsTenantDetail['enters']; onFail: (ex: unknown) => void;
}) {
  const [enabled, setEnabled] = useState(false);
  const [enterCd, setEnterCd] = useState(enters[0]?.enterCd ?? '');
  const [confirm, setConfirm] = useState('');
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<string | null>(null);
  const [result, setResult] = useState<OpsDemoRebuildResult | null>(null);
  useEffect(() => {
    api.demoRebuildStatus().then((r) => setEnabled(r.enabled), () => setEnabled(false));
  }, [api]);
  if (!enabled || enters.length === 0) return null;
  const phrase = `${tenantId} 데모`;

  const run = async () => {
    setBusy(true);
    setMsg(null);
    setResult(null);
    try {
      const r = await api.rebuildDemo(tenantId, enterCd, confirm);
      setResult(r);
      const failed = r.steps.filter((s) => !s.ok).length;
      const rows = Object.values(r.deleted).reduce((a, b) => a + b, 0);
      setMsg(`${rows}행을 지우고 데모 데이터를 만들었어요${failed ? ` (실패 ${failed}단계)` : ''}`);
      setConfirm('');
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '만들지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  return (
    <section aria-label="데모 데이터 다시 만들기">
      <h3>데모 데이터 다시 만들기</h3>
      <p className="muted sm">
        사원·조직·출퇴근·휴가·결재·급여 차수와 admin 밖의 계정을 모두 지우고, 시험용 사원 26명과 발령·가족·급여 정보·
        최근 출퇴근·신청서 양식을 새로 넣어요. 공휴일·공통코드·회사 설정·메뉴·역할은 남아요. 되돌릴 수 없어요.
      </p>
      <div className="form__row">
        {enters.length > 1 && (
          <label>법인
            <select value={enterCd} onChange={(e) => setEnterCd(e.target.value)}>
              {enters.map((x) => <option key={x.enterCd} value={x.enterCd}>{x.enterName} ({x.enterCd})</option>)}
            </select>
          </label>
        )}
        <label>확인 문구 <span className="muted sm">‘{phrase}’ 입력</span>
          <input aria-label="데모 확인 문구" value={confirm} onChange={(e) => setConfirm(e.target.value)} placeholder={phrase} />
        </label>
      </div>
      <Actions>
        <button className="btn btn--primary" disabled={busy || confirm.trim() !== phrase} onClick={() => void run()}>
          {busy ? '만드는 중…' : '지우고 다시 만들기'}
        </button>
      </Actions>
      {msg && <p className="badge" role="status">{msg}</p>}
      {result && (
        <ul className="sm" aria-label="데모 단계 결과">
          {result.steps.map((s) => (
            <li key={s.step}>{s.ok ? '✓' : '✕'} {s.step}{s.message ? ` — ${s.message}` : ''}</li>
          ))}
        </ul>
      )}
    </section>
  );
}

/** 무료체험 신청 목록 (#178): 승인하면 체험 고객사를 만들고, 거절은 사유 필수. */
function TrialApplications({ api, onFail }: { api: OpsApi; onFail: (ex: unknown) => void }) {
  const [rows, setRows] = useState<OpsTrialApplication[] | null>(null);
  const [rejecting, setRejecting] = useState<number | null>(null);
  const [reason, setReason] = useState('');
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => api.trialApplications().then(setRows, onFail), [api, onFail]);
  useEffect(() => { void load(); }, [load]);

  const run = async (work: () => Promise<string>) => {
    setBusy(true);
    setMsg(null);
    try {
      setMsg(await work());
      await load();
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '처리하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  const approve = (id: number) => run(async () => {
    const r = await api.approveTrial(id);
    return `체험 고객사 ${r.tenantId}를 만들었어요(종료 ${day(r.trialEndsAt)})`;
  });

  const reject = (e: FormEvent, id: number) => {
    e.preventDefault();
    const why = reason.trim();
    if (!why || why.length > 150) { setMsg('거절 사유를 1~150자로 입력해 주세요'); return; }
    void run(async () => {
      await api.rejectTrial(id, why);
      setRejecting(null);
      setReason('');
      return '신청을 거절했어요';
    });
  };

  if (rows === null) return <p className="muted">불러오는 중…</p>;
  return (
    <section aria-label="무료체험 신청">
      {msg && <p className="badge" role="status">{msg}</p>}
      <div className="table-wrap">
      <table className="code-table table--cards" aria-label="무료체험 신청 목록">
        <thead>
          <tr><th>번호</th><th>회사</th><th>담당자</th><th>연락처</th><th>인원</th><th>상태</th><th>신청일</th><th /></tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.applicationId}>
              <td data-label="번호">{r.applicationId}</td>
              <td className="table__main">{r.companyName}</td>
              <td data-label="담당자">{r.purged ? '(파기)' : r.contactName}</td>
              <td data-label="연락처">{r.purged ? '' : `${r.email ?? ''} ${r.phone ?? ''}`}</td>
              <td data-label="인원">{r.headcountBand.replace('_PLUS', '+').replace('_', '~')}</td>
              <td data-label="상태">
                {TRIAL_STATUS_LABEL[r.status] ?? r.status}
                {r.tenantId && <span className="muted sm"> {r.tenantId}</span>}
                {r.rejectReason && <span className="muted sm"> ({r.rejectReason})</span>}
              </td>
              <td data-label="신청일">{day(r.createdAt)}</td>
              <td className="code-table__actions btn-row">
                {r.status === 'PENDING' && (rejecting === r.applicationId ? (
                  <form className="btn-row" onSubmit={(e) => reject(e, r.applicationId)} aria-label={`신청 ${r.applicationId} 거절`}>
                    <input className="input" aria-label="거절 사유" maxLength={150} value={reason}
                      onChange={(e) => setReason(e.target.value)} />
                    <button className="btn btn--ghost" type="submit" disabled={busy}>거절</button>
                    <button className="btn btn--ghost" type="button" onClick={() => setRejecting(null)}>취소</button>
                  </form>
                ) : (
                  <>
                    <button className="btn" disabled={busy} onClick={() => void approve(r.applicationId)}>승인</button>
                    <button className="btn btn--ghost" disabled={busy}
                      onClick={() => { setRejecting(r.applicationId); setReason(''); }}>거절…</button>
                  </>
                ))}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      </div>
    </section>
  );
}

function OpsHome({ api, loginId, onLogout }: { api: OpsApi; loginId: string; onLogout: () => void }) {
  const [tab, setTab] = useState<'tenants' | 'trials' | 'audit' | 'loginBg' | 'policies'>('tenants');
  const [selected, setSelected] = useState<string | null>(null);
  const [tenants, setTenants] = useState<OpsTenantRow[] | null>(null);
  const [logs, setLogs] = useState<OpsAuditEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const fail = useCallback((ex: unknown) => {
    if (ex instanceof ApiError && ex.status === 401) { onLogout(); return; }
    setNotice(null);
    setError(ex instanceof ApiError ? ex.message : '불러오지 못했어요');
  }, [onLogout]);
  const toast = useCallback((t: string) => { setError(null); setNotice(t); }, []);

  useEffect(() => {
    setError(null);
    setNotice(null);
    if (tab === 'tenants') { if (selected === null) api.tenants().then(setTenants, fail); }
    else if (tab === 'audit') api.auditLogs().then(setLogs, fail);
  }, [api, tab, fail, selected]);

  const logout = async () => {
    try { await api.logout(); } finally { onLogout(); }
  };

  return (
    <main className="ops-console">
      <header className="ops-console__head">
        <h1>운영자 콘솔</h1>
        <span className="muted sm">{loginId}</span>
        <button className="btn btn--ghost" onClick={() => void logout()}>로그아웃</button>
      </header>
      <nav role="tablist" aria-label="운영자 메뉴">
        <button role="tab" aria-selected={tab === 'tenants'} className="glass pill" onClick={() => setTab('tenants')}>고객사 목록</button>
        <button role="tab" aria-selected={tab === 'trials'} className="glass pill" onClick={() => setTab('trials')}>무료체험 신청</button>
        <button role="tab" aria-selected={tab === 'audit'} className="glass pill" onClick={() => setTab('audit')}>감사 기록</button>
        <button role="tab" aria-selected={tab === 'loginBg'} className="glass pill" onClick={() => setTab('loginBg')}>기본 로그인 배경</button>
        <button role="tab" aria-selected={tab === 'policies'} className="glass pill" onClick={() => setTab('policies')}>모듈 정책</button>
      </nav>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {notice && <p className="badge" role="status">{notice}</p>}
      {tab === 'policies' ? (
        <ModulePolicyTable api={api} tenantId={null} onFail={fail} />
      ) : tab === 'loginBg' ? (
        <DefaultLoginBackgroundCard load={api.loginBackground} save={api.saveLoginBackground}
          remove={api.removeLoginBackground} onFail={fail} toast={toast} />
      ) : tab === 'trials' ? (
        <TrialApplications api={api} onFail={fail} />
      ) : tab === 'tenants' && selected !== null ? (
        <TenantDetail api={api} tenantId={selected} onClose={() => setSelected(null)} onFail={fail} />
      ) : tab === 'tenants' ? (
        tenants === null ? <p className="muted">불러오는 중…</p> : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="고객사 목록">
              <thead>
                <tr><th>고객사</th><th>이름</th><th>상태</th><th>법인 수</th><th>사원 수</th><th>체험 만료일</th></tr>
              </thead>
              <tbody>
                {tenants.map((t) => (
                  <tr key={t.tenantId}>
                    <td data-label="고객사">{t.tenantId}</td>
                    <td className="table__main">
                      <button className="btn btn--ghost" aria-label={`${t.tenantName} 상세`}
                        onClick={() => setSelected(t.tenantId)}>{t.tenantName}</button>
                    </td>
                    <td data-label="상태">{TENANT_STATUS_LABEL[t.status] ?? t.status}</td>
                    <td data-label="법인 수">{t.enterCount}</td>
                    <td data-label="사원 수">{t.employeeCount}</td>
                    <td data-label="체험 만료일">{t.status === 'TRIAL' ? day(t.trialEndsAt) : '-'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )
      ) : (
        logs === null ? <p className="muted">불러오는 중…</p> : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="감사 기록">
              <thead>
                <tr><th>시각</th><th>운영자</th><th>고객사</th><th>작업</th><th>내용</th><th>IP</th></tr>
              </thead>
              <tbody>
                {logs.map((l) => (
                  <tr key={l.logId}>
                    <td className="nowrap table__main" data-label="시각">{time(l.occurredAt)}</td>
                    <td data-label="운영자">{l.opsLoginId}</td>
                    <td data-label="고객사">{l.tenantId ?? '-'}</td>
                    <td data-label="작업">{OPS_ACTION_LABEL[l.action] ?? l.action}</td>
                    <td data-label="내용">{l.detail ?? ''}</td>
                    <td data-label="IP">{l.clientIp ?? ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )
      )}
    </main>
  );
}

/** 운영자 콘솔 전체. 들어오면 운영자 세션을 확인하고, 없으면 운영자 로그인 화면. */
export function OpsApp({ api }: { api: OpsApi }) {
  const [loginId, setLoginId] = useState<string | null | undefined>(undefined);

  useEffect(() => {
    api.me().then((m) => setLoginId(m.loginId), () => setLoginId(null));
  }, [api]);

  if (loginId === undefined) return <main className="ops-login"><p className="muted">확인 중…</p></main>;
  if (loginId === null) return <OpsLogin api={api} onLogin={setLoginId} />;
  return <OpsHome api={api} loginId={loginId} onLogout={() => setLoginId(null)} />;
}
