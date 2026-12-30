import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Badge, Card, CardHead, Modal, PageHead, Segmented } from '../components/ui';
import {
  tenantRoleApi, validateRoleName, WORK_PERMS,
  type RoleMember, type TenantRole, type TenantRoleApi, type TenantRoles,
} from '../api/tenantRoles';
import { canManageRoles, moduleEnabled, NAV } from '../nav';
import { menuApi, type MenuApi } from '../api/menus';
import { MenuChangeLogPanel } from './MenuChangeLogPanel';
import { RoleScreenPermPanel } from './RoleScreenPermPanel';
import { RoleUserSheet } from './RoleUserSheet';
import { useData, useStore } from '../state/store';
import { useRevealScroll } from '../hooks/useRevealScroll';

/**
 * 시스템관리 > 역할·권한 (#180). 그룹 관리자가 고객사 역할을 만들고 이름·권한을 고른다.
 * 기본 역할은 지울 수 없고, 권한 수정 불가 역할(그룹 관리자·자동 역할)은 체크를 막는다. 사용 중인 역할은 지울 수 없다(사용처 보기).
 * 실제 차단은 서버 ROLE_MANAGE 검사가 한다.
 */
export function TenantRolesPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManageRoles(me.permissions)) {
    return (
      <>
        <PageHead title="역할·권한" />
        <Card i={1}>
          <CardHead title="그룹 관리자만 볼 수 있어요" sub="역할·권한은 그룹 관리자 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <TenantRoleManager payrollEnabled={moduleEnabled('payroll', me.modules)} api={tenantRoleApi} toast={toast} currentEnterCd={me.enterCd} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

interface Editing { roleCode: string | null; roleName: string; permissions: string[]; permEditable: boolean; copyFrom?: string }

const TABS = ['역할·사번', '화면 권한', '변경 기록'] as const;
type Tab = (typeof TABS)[number];
/** 화면 본문. 스토어 없이 api·toast 만 받아서 테스트할 수 있다. changeApi: 변경 기록 탭(#252). */
export function TenantRoleManager({ api: source, payrollEnabled = true, toast, currentEnterCd, changeApi = menuApi }: {
  api: TenantRoleApi; payrollEnabled?: boolean; toast: (text: string) => void; currentEnterCd?: string; changeApi?: MenuApi;
}) {
  // 화면을 다른 대메뉴로 옮겨도 원래 모듈을 따른다. 저장용 역할·화면 권한 원본은 유지한다.
  const api = useMemo<TenantRoleApi>(() => {
    if (payrollEnabled) return source;
    const screens = new Set<string>(NAV.filter((n) => n.module === 'payroll').map((n) => n.id));
    const visibleScreen = (s: { screenId: string }) => !screens.has(s.screenId);
    const visibleRole = (code: string) => code !== 'PAYROLL';
    const visiblePerm = (p: { permCode: string }) => !p.permCode.startsWith('PAYROLL_');
    return {
      ...source,
      list: async () => {
        const d = await source.list();
        return { roles: d.roles.filter((r) => visibleRole(r.roleCode)), permissions: d.permissions.filter(visiblePerm) };
      },
      screenPerms: async () => {
        const t = await source.screenPerms();
        return { ...t, groups: t.groups.map((g) => ({ ...g, screens: g.screens.filter(visibleScreen) }))
          .filter((g) => g.screens.length > 0) };
      },
      users: async (query) => {
        const d = await source.users(query);
        return { ...d, rows: d.rows.map((u) => ({
          ...u, roles: u.roles.filter(visibleRole), permissions: u.permissions.filter(visiblePerm),
          screens: u.screens.filter(visibleScreen),
        })) };
      },
    };
  }, [source, payrollEnabled]);
  const [data, setData] = useState<TenantRoles | null>(null);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [usage, setUsage] = useState<{ role: TenantRole; members: RoleMember[] } | null>(null);
  const [newLogin, setNewLogin] = useState('');
  const [sheetRole, setSheetRole] = useState('');
  // '사번 보기'를 누르면 아래 사원 목록으로 화면을 옮긴다
  const sheetRef = useRevealScroll(sheetRole);
  const [tab, setTab] = useState<Tab>('역할·사번');
  const [screenRole, setScreenRole] = useState('');

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  useEffect(() => {
    let alive = true;
    api.list().then((d) => { if (alive) setData(d); }, fail);
    return () => { alive = false; };
  }, [api, reload, fail]);

  const permName = (code: string) => data?.permissions.find((p) => p.permCode === code)?.permName ?? code;
  const close = useCallback(() => setEditing(null), []);
  const closeUsage = useCallback(() => setUsage(null), []);

  const openNew = () => { setEditing({ roleCode: null, roleName: '', permissions: [], permEditable: true }); setFormError(null); };
  const openEdit = (r: TenantRole) => {
    setEditing({ roleCode: r.roleCode, roleName: r.roleName, permissions: [...r.permissions], permEditable: r.permEditable });
    setFormError(null);
  };
  /** 역할 복사: 기존 역할을 원본으로 새 역할(기능 권한·화면 권한 복사, #251). */
  const openCopy = (r: TenantRole) => {
    setEditing({ roleCode: null, roleName: `${r.roleName} 복사본`.slice(0, 50), permissions: [...r.permissions], permEditable: true, copyFrom: r.roleCode });
    setFormError(null);
  };
  const openScreens = (r: TenantRole) => { setScreenRole(r.roleCode); setTab('화면 권한'); };
  const togglePerm = (code: string) => setEditing((e) => e && ({
    ...e, permissions: e.permissions.includes(code) ? e.permissions.filter((p) => p !== code) : [...e.permissions, code],
  }));

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateRoleName(editing.roleName);
    if (err) { setFormError(err); return; }
    setSaving(true);
    try {
      const req = { roleName: editing.roleName.trim(), permissions: editing.permissions };
      const r = editing.roleCode ? await api.update(editing.roleCode, req)
        : await api.create(editing.copyFrom ? { ...req, copyFrom: editing.copyFrom } : req);
      setEditing(null);
      setReload((n) => n + 1);
      toast(`${r.roleName} 역할을 ${editing.roleCode ? '저장' : editing.copyFrom ? '복사해 만들' : '만들'}었어요`);
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  const remove = async (r: TenantRole) => {
    try {
      await api.remove(r.roleCode);
      setReload((n) => n + 1);
      toast(`${r.roleName} 역할을 지웠어요`);
    } catch (ex) {
      fail(ex);
    }
  };

  const openUsage = async (r: TenantRole) => {
    try {
      setNewLogin('');
      setUsage({ role: r, members: await api.members(r.roleCode) });
    } catch (ex) {
      fail(ex);
    }
  };
  const changeMember = async (op: () => Promise<RoleMember[]>, done: string) => {
    if (!usage) return;
    try {
      const members = await op();
      setUsage({ ...usage, members });
      setNewLogin('');
      setReload((n) => n + 1);
      toast(done);
    } catch (ex) {
      fail(ex);
    }
  };

  return (
    <>
      <PageHead
        title="역할·권한"
        sub="우리 고객사의 역할이에요. 권한 목록은 서비스가 정하고, 역할마다 권한을 골라요"
        right={
          <>
            <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
            <button className="glass pill" onClick={openNew} aria-label="역할 추가" disabled={data === null}><LuPlus /> 역할 추가</button>
          </>
        }
      />

      <div className="section-stack">
      <Segmented options={TABS} value={tab} onChange={setTab} label="역할·권한 탭" />
      {tab === '변경 기록' && <MenuChangeLogPanel api={changeApi} />}
      {tab === '화면 권한' && data !== null && (
        <RoleScreenPermPanel api={api} defs={data} role={screenRole} onRoleChange={setScreenRole}
          onSaved={() => setReload((n) => n + 1)} toast={toast} />
      )}
      {tab === '역할·사번' && (
      <>
      <Card i={1}>
        <CardHead title="역할 목록" sub="기본 역할은 지울 수 없어요. 사용 중인 역할은 사용처에서 먼저 빼야 지울 수 있어요" />
        {data === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : (
          <div className="table-wrap">
          <table className="code-table table--cards" aria-label="역할 목록">
            <thead>
              <tr><th>역할</th><th className="hide-sm">권한</th><th>사용</th><th /></tr>
            </thead>
            <tbody>
              {data.roles.map((r) => (
                <tr key={r.roleCode}>
                  <td className="table__main">
                    {r.roleName} {r.builtin && <Badge>기본</Badge>} {r.computed && <Badge tone="amber">자동</Badge>}
                  </td>
                  <td className="hide-sm sm">{r.permissions.filter((code) => payrollEnabled || !code.startsWith('PAYROLL_')).map(permName).join(', ') || '—'}</td>
                  <td className="nowrap" data-label="사용">{r.userCount === null ? '자동' : `${r.userCount}명`}</td>
                  <td className="code-table__actions btn-row">
                    <button className="btn btn--ghost" onClick={() => setSheetRole(r.roleCode)} aria-label={`${r.roleName} 사번 보기`}
                      aria-pressed={sheetRole === r.roleCode}>사번 보기</button>
                    <button className="btn btn--ghost" onClick={() => openScreens(r)} aria-label={`${r.roleName} 화면 권한`}>화면 권한</button>
                    <button className="btn btn--ghost" onClick={() => openEdit(r)} aria-label={`${r.roleName} 수정`}>수정</button>
                    <button className="btn btn--ghost" onClick={() => openCopy(r)} aria-label={`${r.roleName} 복사`}>복사</button>
                    {!r.computed && (
                      <button className="btn btn--ghost" onClick={() => void openUsage(r)} aria-label={`${r.roleName} 사용처`}>사용처</button>
                    )}
                    {!r.builtin && (
                      <button
                        className="btn btn--ghost"
                        onClick={() => void remove(r)}
                        disabled={(r.userCount ?? 0) > 0}
                        title={(r.userCount ?? 0) > 0 ? '사용 중인 역할은 지울 수 없어요. 사용처에서 먼저 빼 주세요' : undefined}
                        aria-label={`${r.roleName} 삭제`}
                      >삭제</button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
        )}
      </Card>

      {data !== null && (
        <div ref={sheetRef} className="reveal-anchor">
          <RoleUserSheet api={api} defs={data} role={sheetRole} onRoleChange={setSheetRole}
            onChanged={() => setReload((n) => n + 1)} reloadKey={reload} toast={toast} />
        </div>
      )}
      </>
      )}
      </div>

      <Modal open={editing !== null} onClose={close} title={editing?.roleCode ? '역할 수정' : editing?.copyFrom ? '역할 복사' : '역할 추가'}>
        {editing && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate>
            <label className="field">
              <span className="field__label">역할 이름 (1~50자)</span>
              <input className="input" aria-label="역할 이름" value={editing.roleName}
                onChange={(e) => { const v = e.target.value; setEditing((x) => x && ({ ...x, roleName: v })); }} />
            </label>
            {editing.copyFrom && (
              <p className="muted sm">원본 역할의 기능·작업 권한과 모든 법인의 화면 권한을 그대로 복사해요. 화면 권한은 만든 뒤 "화면 권한" 탭에서 고쳐요</p>
            )}
            <fieldset className="field" aria-label="기능 권한">
              <span className="field__label">{editing.copyFrom ? '기능 권한' : '기능·작업 권한'}{!editing.permEditable && ' — 이 역할은 권한을 바꿀 수 없어요'}</span>
              <span className="muted sm">{editing.copyFrom ? '작업 권한은 복사 후 역할 수정에서 바꿀 수 있어요' : `회사 설정에는 화면 권한 외에 ‘${permName('EMP_WRITE')}’ 권한도 필요해요`}</span>
              {(data?.permissions ?? []).filter((p) => !editing.copyFrom || !WORK_PERMS.includes(p.permCode)).map((p) => (
                <label key={p.permCode} className="sm">
                  <input type="checkbox" aria-label={`권한 ${p.permCode}`} checked={editing.permissions.includes(p.permCode)}
                    disabled={!editing.permEditable} onChange={() => togglePerm(p.permCode)} /> {p.permName}
                </label>
              ))}
            </fieldset>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={close}>취소</button>
              <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={usage !== null} onClose={closeUsage} title={usage ? `${usage.role.roleName} 사용처` : '사용처'}>
        {usage && (
          <>
            {usage.members.length === 0 ? (
              <p className="muted">이 역할을 가진 계정이 없어요</p>
            ) : (
              <div className="table-wrap">
              <table className="code-table table--fill" aria-label="사용처 목록">
                <thead><tr><th>법인</th><th>아이디</th><th /></tr></thead>
                <tbody>
                  {usage.members.map((m) => (
                    <tr key={`${m.enterCd}:${m.loginId}`}>
                      <td>{m.enterName}</td>
                      <td>{m.loginId}{!m.active && ' (사용 안 함)'}</td>
                      <td className="code-table__actions btn-row">
                        <button className="btn btn--ghost" aria-label={`${m.loginId} 빼기`}
                          disabled={currentEnterCd !== undefined && m.enterCd !== currentEnterCd}
                          title={currentEnterCd !== undefined && m.enterCd !== currentEnterCd ? '이 역할을 빼려면 해당 법인으로 전환해 주세요' : undefined}
                          onClick={() => void changeMember(() => api.removeMember(usage.role.roleCode, m.loginId), `${m.loginId} 계정에서 역할을 뺐어요`)}>
                          빼기
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              </div>
            )}
            <form className="form" onSubmit={(e) => {
              e.preventDefault();
              void changeMember(() => api.addMember(usage.role.roleCode, newLogin), `${newLogin.trim()} 계정에 역할을 줬어요`);
            }}>
              <label className="field">
                <span className="field__label">지금 법인 계정에 주기 (아이디)</span>
                <input className="input" aria-label="역할 줄 아이디" autoComplete="off" value={newLogin} onChange={(e) => setNewLogin(e.target.value)} />
              </label>
              <div className="form__actions">
                <button type="submit" className="btn btn--primary" disabled={newLogin.trim() === ''}>주기</button>
              </div>
            </form>
          </>
        )}
      </Modal>
    </>
  );
}
