import { Fragment, useCallback, useEffect, useRef, useState } from 'react';
import { LuChevronDown, LuChevronRight } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal } from '../components/ui';
import type { PasswordResetResult, RoleUser, RoleUserPage, RoleUserSort, TenantRoleApi, TenantRoles } from '../api/tenantRoles';
import { useIsMobile } from '../hooks/useMediaQuery';

const SORTS: { value: string; label: string }[] = [
  { value: 'empNo:asc', label: '사번 ↑' }, { value: 'empNo:desc', label: '사번 ↓' },
  { value: 'name:asc', label: '이름 ↑' }, { value: 'name:desc', label: '이름 ↓' },
  { value: 'permCount:desc', label: '권한 수 많은 순' }, { value: 'permCount:asc', label: '권한 수 적은 순' },
];
const PAGE_SIZE = 50;

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/**
 * 역할·권한 화면 하단의 사번별 권한 목록 시트(#253). 현재 법인 계정만(서버 GET /api/admin/roles/users, ROLE_MANAGE).
 * 행을 펼치면 실제 권한(역할 권한의 합, 자동 역할 포함)과 출처 역할, 화면별 조회·저장·삭제와 출처 역할(#251)을 보여 주고, 그 자리에서 역할을 주고 뺀다
 * (기존 members API — 마지막 그룹 관리자 회수 거부 등은 서버 안내 그대로). 개인정보는 사번·이름·부서까지만.
 */
export function RoleUserSheet({ api, defs, role, onRoleChange, onChanged, reloadKey, toast }: {
  api: TenantRoleApi; defs: TenantRoles; role: string; onRoleChange: (roleCode: string) => void;
  onChanged: () => void; reloadKey: number; toast: (text: string) => void;
}) {
  const mobile = useIsMobile();
  const [q, setQ] = useState('');
  const [perm, setPerm] = useState('');
  const [sort, setSort] = useState('empNo:asc');
  const [page, setPage] = useState(0);
  const [data, setData] = useState<RoleUserPage | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [grant, setGrant] = useState<Record<string, string>>({});
  const [own, setOwn] = useState(0);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  // 검색·필터가 바뀌면 첫 페이지로.
  useEffect(() => { setPage(0); }, [q, role, perm, sort]);

  useEffect(() => {
    let alive = true;
    const [by, dir] = sort.split(':');
    api.users({ q: q.trim() || undefined, role: role || undefined, perm: perm || undefined, sort: by as RoleUserSort, desc: dir === 'desc', page, size: PAGE_SIZE })
      .then((d) => { if (alive) setData(d); }, fail);
    return () => { alive = false; };
  }, [api, q, role, perm, sort, page, reloadKey, own, fail]);

  const roleName = (code: string) => defs.roles.find((r) => r.roleCode === code)?.roleName ?? code;
  const computed = (code: string) => defs.roles.find((r) => r.roleCode === code)?.computed ?? false;

  const change = async (op: () => Promise<unknown>, done: string) => {
    try {
      await op();
      setOwn((n) => n + 1);
      onChanged();
      toast(done);
    } catch (ex) {
      fail(ex);
    }
  };
  const give = (u: RoleUser) => {
    const code = grant[u.loginId];
    if (!code) return;
    setGrant((g) => ({ ...g, [u.loginId]: '' }));
    void change(() => api.addMember(code, u.loginId), `${u.loginId} 계정에 ${roleName(code)} 역할을 줬어요`);
  };
  const take = (u: RoleUser, code: string) =>
    void change(() => api.removeMember(code, u.loginId), `${u.loginId} 계정에서 ${roleName(code)} 역할을 뺐어요`);

  const who = (u: RoleUser) => u.empName ?? u.loginId;

  const chips = (u: RoleUser) => (
    <span className="btn-row" style={{ flexWrap: 'wrap' }}>
      {u.roles.map((code) => (
        <Badge key={code} tone={computed(code) ? 'amber' : 'blue'}>{roleName(code)}</Badge>
      ))}
    </span>
  );

  const detail = (u: RoleUser) => {
    const assignable = defs.roles.filter((r) => !r.computed && !u.roles.includes(r.roleCode));
    return (
      <div className="form" aria-label={`${u.loginId} 권한 상세`}>
        <ul className="sm" aria-label={`${u.loginId} 권한 목록`}>
          {u.permissions.length === 0 && <li className="muted">권한이 없어요</li>}
          {u.permissions.map((p) => (
            <li key={p.permCode}>
              <code>{p.permCode}</code> {p.permName} <span className="muted">— {p.fromRoles.map(roleName).join(', ')}</span>
            </li>
          ))}
        </ul>
        {(u.screens ?? []).length > 0 && (
          <div className="table-wrap">
            <table className="code-table table--fill" aria-label={`${u.loginId} 화면 권한`}>
              <thead><tr><th>화면</th><th>조회</th><th>저장</th><th>삭제</th><th>역할</th></tr></thead>
              <tbody>
                {u.screens.map((s) => (
                  <tr key={s.screenId}>
                    <td>{s.label}</td>
                    <td>{s.view ? '○' : '—'}</td>
                    <td>{s.write ? '○' : '—'}</td>
                    <td>{s.delete ? '○' : '—'}</td>
                    <td className="muted sm">{s.fromRoles.length === 0 ? '모든 사용자' : s.fromRoles.map(roleName).join(', ')}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        <div className="btn-row" style={{ flexWrap: 'wrap' }}>
          {u.roles.filter((code) => !computed(code)).map((code) => (
            <button key={code} className="btn btn--ghost" aria-label={`${u.loginId} ${roleName(code)} 빼기`}
              onClick={() => take(u, code)}>{roleName(code)} 빼기</button>
          ))}
          {assignable.length > 0 && (
            <>
              <select className="input" aria-label={`${u.loginId} 줄 역할`} value={grant[u.loginId] ?? ''}
                onChange={(e) => { const v = e.target.value; setGrant((g) => ({ ...g, [u.loginId]: v })); }}>
                <option value="">역할 고르기</option>
                {assignable.map((r) => <option key={r.roleCode} value={r.roleCode}>{r.roleName}</option>)}
              </select>
              <button className="btn btn--primary" aria-label={`${u.loginId} 역할 주기`} disabled={!grant[u.loginId]}
                onClick={() => give(u)}>주기</button>
            </>
          )}
        </div>
      </div>
    );
  };

  const toggle = (u: RoleUser) => setOpen((o) => (o === u.loginId ? null : u.loginId));
  const toggleButton = (u: RoleUser) => (
    <button className="btn btn--ghost" aria-expanded={open === u.loginId} aria-label={`${u.loginId} 권한 펼치기`} onClick={() => toggle(u)}>
      {open === u.loginId ? <LuChevronDown /> : <LuChevronRight />} {u.permissions.length}개
    </button>
  );

  // 비밀번호 초기화(#256): 확인 창 → 서버가 만든 임시 비밀번호를 한 번만 보여 준다. 창을 닫으면 상태에서 지운다.
  const [resetFor, setResetFor] = useState<RoleUser | null>(null);
  const [resetting, setResetting] = useState(false);
  const [issued, setIssued] = useState<PasswordResetResult | null>(null);
  // 같은 계정의 창을 다시 열어도 이전 요청의 응답은 버린다.
  const resetRequest = useRef(0);
  const closeReset = () => {
    resetRequest.current++;
    setResetFor(null);
    setIssued(null);
    setResetting(false);
  };
  const doReset = async () => {
    if (!resetFor || resetting) return;
    const request = ++resetRequest.current;
    setResetting(true);
    try {
      const result = await api.resetPassword(resetFor.loginId);
      if (request === resetRequest.current) setIssued(result);
    } catch (ex) {
      if (request !== resetRequest.current) return;
      setResetFor(null);
      fail(ex);
    } finally {
      if (request === resetRequest.current) setResetting(false);
    }
  };
  const copy = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast('임시 비밀번호를 복사했어요');
    } catch {
      toast('복사하지 못했어요. 직접 골라 복사해 주세요');
    }
  };
  const resetButton = (u: RoleUser) => (
    <button className="btn btn--ghost" disabled={resetFor !== null} aria-label={`${u.loginId} 비밀번호 초기화`} onClick={() => setResetFor(u)}>비밀번호 초기화</button>
  );

  const pages = data ? Math.max(1, Math.ceil(data.total / data.size)) : 1;

  return (
    <Card i={2}>
      <CardHead title="사번별 권한 목록" sub="지금 법인 계정이에요. 행을 펼치면 권한과 어느 역할에서 왔는지 보이고, 역할을 주고 뺄 수 있어요" />
      <div className="toolbar btn-row" style={{ flexWrap: 'wrap' }}>
        <input className="input" aria-label="사번별 검색" placeholder="이름·사번·아이디" value={q} onChange={(e) => setQ(e.target.value)} />
        <select className="input" aria-label="역할 필터" value={role} onChange={(e) => onRoleChange(e.target.value)}>
          <option value="">모든 역할</option>
          {defs.roles.map((r) => <option key={r.roleCode} value={r.roleCode}>{r.roleName}</option>)}
        </select>
        <select className="input" aria-label="권한 필터" value={perm} onChange={(e) => setPerm(e.target.value)}>
          <option value="">모든 권한</option>
          {defs.permissions.map((p) => <option key={p.permCode} value={p.permCode}>{p.permName}</option>)}
        </select>
        <select className="input" aria-label="정렬" value={sort} onChange={(e) => setSort(e.target.value)}>
          {SORTS.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}
        </select>
      </div>
      {data === null ? (
        <p className="muted code-empty">불러오는 중…</p>
      ) : data.rows.length === 0 ? (
        <p className="muted code-empty">조건에 맞는 계정이 없어요</p>
      ) : mobile ? (
        <ul className="list" aria-label="사번별 권한 목록">
          {data.rows.map((u) => (
            <li key={u.loginId} className="glass card">
              <div className="table__main">
                {who(u)} <span className="muted sm">{u.empNo ?? '사번 없음'} · {u.loginId}</span> {!u.active && <Badge tone="red">사용 안 함</Badge>}
              </div>
              <div className="muted sm">{u.deptName ?? '부서 없음'}</div>
              {chips(u)}
              <Actions>{resetButton(u)}{toggleButton(u)}</Actions>
              {open === u.loginId && detail(u)}
            </li>
          ))}
        </ul>
      ) : (
        <div className="table-wrap">
          <table className="code-table" aria-label="사번별 권한 목록">
            <thead>
              <tr><th>사번</th><th>이름</th><th>부서</th><th>아이디</th><th>역할</th><th>권한 수</th><th>계정</th></tr>
            </thead>
            <tbody>
              {data.rows.map((u) => (
                <Fragment key={u.loginId}>
                  <tr>
                    <td>{u.empNo ?? '—'}</td>
                    <td>{u.empName ?? '—'}</td>
                    <td>{u.deptName ?? '—'}</td>
                    <td>{u.loginId} {!u.active && <Badge tone="red">사용 안 함</Badge>}</td>
                    <td>{chips(u)}</td>
                    <td>{toggleButton(u)}</td>
                    <td>{resetButton(u)}</td>
                  </tr>
                  {open === u.loginId && (
                    <tr><td colSpan={7}>{detail(u)}</td></tr>
                  )}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {data !== null && (
        <div className="btn-row">
          <span className="muted sm" aria-label="사번별 합계">총 {data.total}명 · {data.page + 1}/{pages}쪽</span>
          <button className="btn btn--ghost" aria-label="이전 쪽" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>이전</button>
          <button className="btn btn--ghost" aria-label="다음 쪽" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>다음</button>
        </div>
      )}
      {resetFor && (
        <Modal open onClose={closeReset} title="비밀번호 초기화">
          {issued ? (
            <div className="form-grid">
              <p className="sm">{who(resetFor)}({issued.loginId}) 계정의 임시 비밀번호예요. 첫 로그인 때 새 비밀번호로 바꾸게 돼요.</p>
              <code className="temp-password" aria-label="임시 비밀번호">{issued.temporaryPassword}</code>
              <p className="sm muted" role="note">창을 닫으면 다시 볼 수 없어요. 본인에게 안전하게 전해 주세요.</p>
              <Actions primary={<button type="button" className="btn btn--primary" onClick={closeReset}>닫기</button>}>
                <button type="button" className="btn btn--ghost" onClick={() => void copy(issued.temporaryPassword)}>복사</button>
              </Actions>
            </div>
          ) : (
            <div className="form-grid">
              <p className="sm">{who(resetFor)}({resetFor.loginId}) 계정의 비밀번호를 초기화할까요? 지금 비밀번호는 바로 못 쓰게 되고, 로그인 중인 세션도 모두 끝나요.</p>
              <Actions primary={<button type="button" className="btn btn--primary" disabled={resetting} onClick={() => void doReset()}>초기화</button>}>
                <button type="button" className="btn btn--ghost" onClick={closeReset}>취소</button>
              </Actions>
            </div>
          )}
        </Modal>
      )}
    </Card>
  );
}
