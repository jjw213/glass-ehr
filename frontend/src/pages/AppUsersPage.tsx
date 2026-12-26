import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuDownload, LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal, PageHead, Segmented } from '../components/ui';
import { EmployeePicker } from '../components/EmployeePicker';
import {
  EMP_STATUS_LABEL, FILTER_LABEL, accountCandidateSearch, appUserApi, createdCsv, validateLoginId,
  type AccountFilter, type AccountRow, type AppUserApi, type CreatedAccount,
} from '../api/appUsers';
import { tenantRoleApi } from '../api/tenantRoles';
import { saveFile } from '../api/employeeImport';
import { canManageRoles, canScreen } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 시스템관리 > 로그인 계정 (#444). 서버 `/api/admin/app-users` 와 같은 ROLE_MANAGE + 화면 권한(appUsers). 실제 차단은 서버가 한다.
 * 재직 중인데 계정이 없는 사원을 찾아 계정을 만들고(회사 이메일이 있으면 설정 링크 메일, 없으면 임시 비밀번호를 한 번만 보여 줌),
 * 사용 중지·다시 사용·잠금 풀기·비밀번호 초기화를 한다. 역할은 역할·권한 화면에서 준다.
 */
export function AppUsersPage() {
  const { me } = useData();
  const { toast, go } = useStore();
  if (!canManageRoles(me.permissions) || !canScreen(me.screens, 'appUsers', 'VIEW')) {
    return (
      <>
        <PageHead title="로그인 계정" />
        <Card i={1}>
          <CardHead title="계정·역할 관리자만 볼 수 있어요" sub="역할·권한 관리 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <AppUserManager api={appUserApi} resetPassword={tenantRoleApi.resetPassword} toast={toast} myLoginId={me.loginId}
    canWrite={canScreen(me.screens, 'appUsers', 'WRITE')} onOpenRoles={() => go('tenantRoles')} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const FILTERS = ['NONE', 'ACTIVE', 'INACTIVE', 'LOCKED', 'ALL'] as const satisfies readonly AccountFilter[];
const FILTER_OPTIONS = FILTERS.map((f) => FILTER_LABEL[f]);
const filterOf = (label: string) => FILTERS.find((f) => FILTER_LABEL[f] === label) ?? 'ALL';
/** 한 번만 보여 줄 결과(만들기·초기화). downloaded 면 다시 내려받지 못한다. */
interface Result { title: string; rows: CreatedAccount[]; downloaded: boolean }

export function AppUserManager({ api, resetPassword, toast, myLoginId, canWrite = true, onOpenRoles, save = saveFile }: {
  api: AppUserApi;
  resetPassword: (loginId: string) => Promise<{ loginId: string; temporaryPassword: string }>;
  toast: (text: string) => void;
  myLoginId: string;
  canWrite?: boolean;
  onOpenRoles?: () => void;
  save?: (f: { blob: Blob; filename: string }) => void;
}) {
  const [filter, setFilter] = useState<AccountFilter>('NONE');
  const [q, setQ] = useState('');
  const [rows, setRows] = useState<AccountRow[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [creating, setCreating] = useState<number[] | null>(null);
  const [loginIds, setLoginIds] = useState<Record<number, string>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<Result | null>(null);
  const [confirmReset, setConfirmReset] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    setLoadError(null);
    const t = setTimeout(() => {
      api.list(filter, q).then((r) => { if (alive) setRows(r); },
        (e) => { if (alive) { setRows([]); setLoadError(errText(e, '계정 목록을 불러오지 못했어요')); } });
    }, q ? 250 : 0);
    return () => { alive = false; clearTimeout(t); };
  }, [api, filter, q, reload]);

  const refresh = () => setReload((n) => n + 1);
  const known = new Map((rows ?? []).filter((r) => r.empId !== null).map((r) => [r.empId!, r]));
  // 사원 선택은 인사 조회 권한 대신 계정 관리 API 의 "계정 없음" 목록에서 찾는다(만들기 API 와 같은 권한·범위).
  const pickerApi = useMemo(() => accountCandidateSearch(api), [api]);

  const openCreate = (empIds: number[]) => { setCreating(empIds); setLoginIds({}); setFormError(null); };

  const submitCreate = async (e: FormEvent) => {
    e.preventDefault();
    if (!creating || creating.length === 0) { setFormError('계정을 만들 사원을 골라 주세요'); return; }
    const bad = creating.map((id) => validateLoginId(loginIds[id] ?? '')).find((x) => x);
    if (bad) { setFormError(bad); return; }
    setBusy(true);
    try {
      const created = await api.create(creating.map((empId) => ({ empId, loginId: loginIds[empId]?.trim() || undefined })));
      setCreating(null);
      setResult({ title: `계정 ${created.length}개를 만들었어요`, rows: created, downloaded: false });
      refresh();
    } catch (ex) {
      setFormError(errText(ex, '계정을 만들지 못했어요'));
    } finally { setBusy(false); }
  };

  const act = async (fn: () => Promise<void>, done: string) => {
    setBusy(true);
    try { await fn(); toast(done); refresh(); } catch (ex) { toast(errText(ex, '처리하지 못했어요')); } finally { setBusy(false); }
  };

  const doReset = async () => {
    if (!confirmReset) return;
    const row = (rows ?? []).find((r) => r.loginId === confirmReset);
    setBusy(true);
    try {
      const r = await resetPassword(confirmReset);
      setResult({ title: '비밀번호를 초기화했어요', downloaded: false, rows: [{ empId: row?.empId ?? 0, empNo: row?.empNo ?? '', empName: row?.empName ?? '',
        loginId: r.loginId, method: 'TEMP', temporaryPassword: r.temporaryPassword }] });
      refresh();
    } catch (ex) {
      toast(errText(ex, '초기화하지 못했어요'));
    } finally { setConfirmReset(null); setBusy(false); }
  };

  const download = () => {
    if (!result || result.downloaded) return;
    save({ blob: new Blob([createdCsv(result.rows)], { type: 'text/csv' }), filename: 'login-accounts.csv' });
    setResult({ ...result, downloaded: true });
  };

  const hasTemp = result?.rows.some((r) => r.temporaryPassword) ?? false;
  const list = rows ?? [];

  return (
    <>
      <PageHead title="로그인 계정" sub="사원을 등록해도 로그인 계정은 따로 만들어야 해요. 계정이 없는 재직자를 찾아 계정을 만들어 주세요" />
      <Card i={1}>
        <CardHead
          title="계정 목록"
          sub="새 계정은 일반 직원 역할로 시작해요. 다른 역할은 역할·권한 화면에서 줘요"
          right={
            <Actions primary={canWrite && <button type="button" className="btn btn--primary" disabled={busy} onClick={() => openCreate([])}><LuPlus /> 계정 만들기</button>}>
              <button type="button" className="glass pill" onClick={refresh} aria-label="새로고침"><LuRefreshCw /></button>
              {onOpenRoles && <button type="button" className="glass pill" onClick={onOpenRoles}>역할 관리</button>}
            </Actions>
          }
        />
        <div className="section-stack">
          <div className="toolbar btn-row" style={{ flexWrap: 'wrap' }}>
            <Segmented small scroll options={FILTER_OPTIONS} value={FILTER_LABEL[filter]} onChange={(v) => setFilter(filterOf(v))} label="계정 필터" />
            <input className="input" type="search" placeholder="이름·사번·아이디로 찾기" aria-label="계정 찾기" value={q} onChange={(e) => setQ(e.target.value)} />
          </div>
          {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}
          {list.length === 0 ? <p className="muted code-empty">{rows ? (filter === 'NONE' ? '계정이 없는 재직자가 없어요' : '조건에 맞는 계정이 없어요') : '불러오는 중이에요…'}</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="로그인 계정 목록">
                <thead><tr><th>사원</th><th>부서</th><th>재직</th><th>아이디</th><th>상태</th><th>마지막 로그인</th><th>역할</th><th /></tr></thead>
                <tbody>
                  {list.map((r) => (
                    <tr key={r.loginId ?? `emp-${r.empId}`}>
                      <td className="table__main">{r.empName ?? '사원 연결 없음'} <span className="muted sm">{r.empNo ?? ''}</span></td>
                      <td data-label="부서">{r.deptName ?? ''}</td>
                      <td data-label="재직">{r.empStatus ? EMP_STATUS_LABEL[r.empStatus] ?? r.empStatus : ''}</td>
                      <td data-label="아이디">{r.loginId ?? <Badge tone="amber">계정 없음</Badge>}</td>
                      <td data-label="상태" className="btn-row">
                        {r.loginId && (r.active ? <Badge tone="green">사용 중</Badge> : <Badge>사용 중지</Badge>)}
                        {r.locked && <Badge tone="red">잠김</Badge>}
                        {r.passwordMustChange && <Badge tone="blue">비밀번호 변경 필요</Badge>}
                        {r.autoCreated && <Badge>자동으로 만듦</Badge>}
                        {r.autoBlock === 'RETIRED' && <Badge tone="amber">퇴직으로 막힘</Badge>}
                        {r.autoBlock === 'BEFORE_HIRE' && <Badge tone="amber">입사일에 사용</Badge>}
                        {r.firstPasswordNeeded && <Badge tone="red">첫 비밀번호 안내 필요</Badge>}
                      </td>
                      <td data-label="마지막 로그인">{r.lastLoginAt ? r.lastLoginAt.replace('T', ' ').slice(0, 16) : r.loginId ? '—' : ''}</td>
                      <td data-label="역할">{r.loginId ? (r.roles.length ? r.roles.join(', ') : '일반 직원') : ''}</td>
                      <td className="btn-row code-table__actions">
                        {canWrite && !r.loginId && r.empId !== null && r.empStatus !== 'RETIRED' && (
                          <button type="button" className="glass pill" disabled={busy} onClick={() => openCreate([r.empId!])}>만들기</button>
                        )}
                        {canWrite && r.loginId && r.locked && (
                          <button type="button" className="glass pill" disabled={busy} onClick={() => void act(() => api.unlock(r.loginId!), '잠금을 풀었어요')}>잠금 풀기</button>
                        )}
                        {canWrite && r.loginId && r.loginId !== myLoginId && (
                          <button type="button" className="glass pill" disabled={busy} onClick={() => setConfirmReset(r.loginId)}>비밀번호 초기화</button>
                        )}
                        {canWrite && r.loginId && (r.active ? (r.loginId !== myLoginId && (
                          <button type="button" className="glass pill" disabled={busy} onClick={() => void act(() => api.deactivate(r.loginId!), '사용 중지했어요')}>사용 중지</button>
                        )) : (
                          <button type="button" className="glass pill" disabled={busy} onClick={() => void act(() => api.activate(r.loginId!), '다시 사용하게 했어요')}>다시 사용</button>
                        ))}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </Card>

      <Modal open={creating !== null} onClose={() => setCreating(null)} title="로그인 계정 만들기">
        {creating && (
          <form className="form" onSubmit={(e) => void submitCreate(e)} noValidate aria-label="로그인 계정 만들기">
            <div className="field">
              <span className="field__label">사원</span>
              <EmployeePicker label="계정 만들 사원" value={creating} api={pickerApi}
                onChange={(ids) => setCreating(ids)} />
            </div>
            {creating.length > 0 && (
              <div className="section-stack">
                <p className="muted sm">아이디를 비우면 사번을 써요. 회사 이메일이 있는 사원은 비밀번호 설정 메일을 받고, 없으면 임시 비밀번호를 한 번만 보여 드려요.</p>
                {creating.map((empId) => {
                  const r = known.get(empId);
                  return (
                    <label key={empId} className="field">
                      <span className="field__label">{r ? `${r.empName}(${r.empNo})` : `사원 ${empId}`} 아이디</span>
                      <input className="input" maxLength={50} autoComplete="off" placeholder={r?.empNo ?? '비우면 사번'}
                        value={loginIds[empId] ?? ''} onChange={(e) => setLoginIds({ ...loginIds, [empId]: e.target.value })} />
                    </label>
                  );
                })}
              </div>
            )}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setCreating(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>만들기</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={confirmReset !== null} onClose={() => setConfirmReset(null)} title="비밀번호 초기화">
        <div className="form">
          <p className="sm">{confirmReset} 계정의 비밀번호를 임시 비밀번호로 바꿀까요? 그 계정은 로그아웃되고 첫 로그인 때 비밀번호를 바꿔야 해요.</p>
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={() => setConfirmReset(null)}>닫기</button>
            <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void doReset()}>초기화</button>
          </div>
        </div>
      </Modal>

      <Modal open={result !== null} onClose={() => setResult(null)} title={result?.title ?? ''}>
        {result && (
          <div className="form">
            {hasTemp && <p className="badge badge--amber" role="note">임시 비밀번호는 이 창을 닫으면 다시 볼 수 없어요. 본인에게 안전하게 전해 주세요.</p>}
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="만든 계정">
                <thead><tr><th>사원</th><th>아이디</th><th>첫 비밀번호</th></tr></thead>
                <tbody>
                  {result.rows.map((r) => (
                    <tr key={r.loginId}>
                      <td className="table__main">{r.empName} <span className="muted sm">{r.empNo}</span></td>
                      <td data-label="아이디">{r.loginId}</td>
                      <td data-label="첫 비밀번호">{r.method === 'MAIL' ? '설정 메일을 보냈어요'
                        : r.method === 'SSO' ? '회사 계정(SSO)으로 로그인해요' : <code>{r.temporaryPassword}</code>}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="form__actions">
              {hasTemp && result.rows.length > 1 && (
                <button type="button" className="glass pill" disabled={result.downloaded} onClick={download}>
                  <LuDownload /> {result.downloaded ? '내려받았어요' : '결과 내려받기'}
                </button>
              )}
              <button type="button" className="btn btn--primary" onClick={() => setResult(null)}>닫기</button>
            </div>
          </div>
        )}
      </Modal>
    </>
  );
}
