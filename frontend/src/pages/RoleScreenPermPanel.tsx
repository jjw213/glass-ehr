import { Fragment, useCallback, useEffect, useMemo, useState } from 'react';
import { LuChevronDown, LuChevronRight, LuLock } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal } from '../components/ui';
import {
  lockedCell, normalizePerm,
  type SaveScreenPermsResult, type ScreenAct, type ScreenGroup, type ScreenPerm, type ScreenPermTable, type TenantRoleApi, type TenantRoles,
} from '../api/tenantRoles';

const ACTS: { key: ScreenAct; label: string }[] = [
  { key: 'view', label: '조회' }, { key: 'write', label: '저장' }, { key: 'delete', label: '삭제' },
];
type Draft = Record<string, ScreenPerm>;

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/** 서버 값 + 잠금 방지 고정 칸(항상 켜짐)으로 편집 초안을 만든다. */
function draftOf(table: ScreenPermTable, roleCode: string): Draft {
  const out: Draft = {};
  for (const p of table.roles[roleCode] ?? []) out[p.screenId] = { ...p };
  for (const g of table.groups) {
    for (const s of g.screens) {
      for (const a of ACTS) {
        if (lockedCell(table, roleCode, s.screenId, a.key)) {
          const cur = out[s.screenId] ?? { screenId: s.screenId, view: false, write: false, delete: false };
          out[s.screenId] = { ...cur, [a.key]: true, view: true };
        }
      }
    }
  }
  return out;
}

const cell = (d: Draft, id: string, a: ScreenAct) => d[id]?.[a] ?? false;

/** 한 칸을 바꾼다. 저장·삭제를 켜면 조회도 켜고, 조회를 끄면 저장·삭제도 끈다. 잠긴 칸은 그대로. */
function apply(d: Draft, table: ScreenPermTable, roleCode: string, id: string, a: ScreenAct, on: boolean): Draft {
  if (lockedCell(table, roleCode, id, a)) return d;
  const cur = d[id] ?? { screenId: id, view: false, write: false, delete: false };
  let next: ScreenPerm = { ...cur, [a]: on };
  if (a !== 'view' && on) next = { ...next, view: true };
  if (a === 'view' && !on) {
    next = {
      ...next,
      write: lockedCell(table, roleCode, id, 'write') ? cur.write : false,
      delete: lockedCell(table, roleCode, id, 'delete') ? cur.delete : false,
    };
  }
  return { ...d, [id]: next };
}

/**
 * 역할·권한 화면의 "화면 권한" 탭(#251, docs/menu-permission-design.md 3.3·5.2). 역할을 고르면 대메뉴별로 접힌 화면 목록 ×
 * 조회·저장·삭제 체크. 대메뉴 단위 일괄 체크, 저장 전 바뀐 칸 요약, 저장 후 영향받는 사용자 수.
 * 잠금 방지 칸(그룹 관리자의 메뉴 관리·역할·권한, 모든 역할의 홈·설정 조회)은 잠그고 안내한다. 최종 검사는 서버가 한다.
 */
export function RoleScreenPermPanel({ api, defs, role, onRoleChange, onSaved, toast }: {
  api: TenantRoleApi; defs: TenantRoles; role: string; onRoleChange: (roleCode: string) => void;
  onSaved: () => void; toast: (text: string) => void;
}) {
  const [table, setTable] = useState<ScreenPermTable | null>(null);
  const [reload, setReload] = useState(0);
  const [draft, setDraft] = useState<Draft>({});
  const [open, setOpen] = useState<Set<string>>(new Set());
  const [confirm, setConfirm] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<SaveScreenPermsResult | null>(null);
  const roleCode = role || defs.roles[0]?.roleCode || '';

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  useEffect(() => {
    let alive = true;
    api.screenPerms().then((t) => { if (alive) setTable(t); }, fail);
    return () => { alive = false; };
  }, [api, reload, fail]);

  useEffect(() => {
    if (table) setDraft(draftOf(table, roleCode));
    setError(null);
  }, [table, roleCode]);

  const original = useMemo(() => (table ? draftOf(table, roleCode) : {}), [table, roleCode]);
  const labels = useMemo(() => new Map((table?.groups ?? []).flatMap((g) => g.screens.map((s) => [s.screenId, s.label] as const))), [table]);

  /** 바뀐 칸: 화면 × 동작, 켜짐/꺼짐. */
  const changes = useMemo(() => {
    const out: { id: string; act: ScreenAct; on: boolean }[] = [];
    for (const g of table?.groups ?? []) {
      for (const s of g.screens) {
        for (const a of ACTS) {
          const b = cell(original, s.screenId, a.key);
          const n = cell(draft, s.screenId, a.key);
          if (b !== n) out.push({ id: s.screenId, act: a.key, on: n });
        }
      }
    }
    return out;
  }, [table, original, draft]);

  if (table === null) {
    return <Card i={1}><p className="muted code-empty">불러오는 중…</p></Card>;
  }

  const roleName = (code: string) => defs.roles.find((r) => r.roleCode === code)?.roleName ?? code;
  const actLabel = (a: ScreenAct) => ACTS.find((x) => x.key === a)?.label ?? a;
  const toggle = (id: string, a: ScreenAct) => setDraft((d) => apply(d, table, roleCode, id, a, !cell(d, id, a)));
  const allOn = (g: ScreenGroup, a: ScreenAct) => g.screens.length > 0 && g.screens.every((s) => cell(draft, s.screenId, a));
  const bulk = (g: ScreenGroup, a: ScreenAct) => {
    const on = !allOn(g, a);
    setDraft((d) => g.screens.reduce((acc, s) => apply(acc, table, roleCode, s.screenId, a, on), d));
  };
  const toggleGroup = (name: string) => setOpen((o) => {
    const n = new Set(o);
    if (n.has(name)) n.delete(name); else n.add(name);
    return n;
  });
  const locks = [...new Set(table.groups.flatMap((g) => g.screens.flatMap((s) => ACTS
    .map((a) => lockedCell(table, roleCode, s.screenId, a.key)).filter((x): x is string => x !== null))))];

  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const perms = Object.values(draft).map(normalizePerm).filter((p): p is ScreenPerm => p !== null);
      const r = await api.saveScreenPerms(roleCode, perms);
      setConfirm(false);
      setResult(r);
      setReload((n) => n + 1);
      onSaved();
      toast(`${roleName(roleCode)} 화면 권한을 저장했어요`);
    } catch (ex) {
      setConfirm(false);
      setError(errText(ex, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card i={1}>
      <CardHead title="화면 권한" sub="역할마다 화면별 조회·저장·삭제를 정해요. 저장·삭제를 켜면 조회도 켜져요. 바뀐 권한은 그 역할 사용자의 다음 요청부터 반영돼요" />
      <div className="section-stack">
        <div className="toolbar btn-row" style={{ flexWrap: 'wrap' }}>
          <select className="input" aria-label="화면 권한 역할" value={roleCode} onChange={(e) => { onRoleChange(e.target.value); setResult(null); }}>
            {defs.roles.map((r) => <option key={r.roleCode} value={r.roleCode}>{r.roleName}</option>)}
          </select>
          <span className="muted sm" aria-label="바뀐 칸 수">{changes.length === 0 ? '바뀐 칸 없음' : `바뀐 칸 ${changes.length}개`}</span>
        </div>
        {locks.length > 0 && (
          <ul className="sm muted" aria-label="잠금 방지 안내">
            {locks.map((l) => <li key={l}><LuLock /> {l}</li>)}
          </ul>
        )}
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {result && (
          <p className="badge badge--green" role="status" aria-label="저장 결과">
            {roleName(result.roleCode)} 저장 — 바뀐 칸 {result.changed}개, 영향받는 사용자 {result.affectedUsers}명
          </p>
        )}
        <div className="table-wrap">
          <table className="code-table table--fill" aria-label="화면별 권한 표">
            <thead>
              <tr><th>화면</th>{ACTS.map((a) => <th key={a.key} className="nowrap">{a.label}</th>)}</tr>
            </thead>
            <tbody>
              {table.groups.map((g) => {
                const expanded = open.has(g.name);
                const viewCount = g.screens.filter((s) => cell(draft, s.screenId, 'view')).length;
                return (
                  <Fragment key={g.name}>
                    <tr className="table__group">
                      <td>
                        <button type="button" className="btn btn--ghost" aria-expanded={expanded} aria-label={`${g.name} 펼치기`} onClick={() => toggleGroup(g.name)}>
                          {expanded ? <LuChevronDown /> : <LuChevronRight />} {g.name} <span className="muted sm">{viewCount}/{g.screens.length}</span>
                        </button>
                      </td>
                      {ACTS.map((a) => (
                        <td key={a.key}>
                          <input type="checkbox" aria-label={`${g.name} 전체 ${a.label}`} checked={allOn(g, a.key)}
                            disabled={g.screens.length === 0} onChange={() => bulk(g, a.key)} />
                        </td>
                      ))}
                    </tr>
                    {expanded && g.screens.map((s) => (
                      <tr key={s.screenId}>
                        <td className="sm">
                          {s.label} {s.hidden && <Badge>숨김</Badge>} {!s.moduleEnabled && <Badge tone="amber">모듈 꺼짐</Badge>}
                        </td>
                        {ACTS.map((a) => {
                          const lock = lockedCell(table, roleCode, s.screenId, a.key);
                          return (
                            <td key={a.key}>
                              <input type="checkbox" aria-label={`${s.label} ${a.label}`} checked={cell(draft, s.screenId, a.key)}
                                disabled={lock !== null} title={lock ?? undefined} onChange={() => toggle(s.screenId, a.key)} />
                            </td>
                          );
                        })}
                      </tr>
                    ))}
                  </Fragment>
                );
              })}
            </tbody>
          </table>
        </div>
        <Actions label="화면 권한 동작">
          <button className="btn btn--ghost" disabled={changes.length === 0} onClick={() => setDraft(original)}>되돌리기</button>
          <button className="btn btn--primary" aria-label="화면 권한 저장" disabled={changes.length === 0 || saving} onClick={() => setConfirm(true)}>저장</button>
        </Actions>
      </div>

      <Modal open={confirm} onClose={() => setConfirm(false)} title={`${roleName(roleCode)} 화면 권한 저장`}>
        <div className="form">
          <p className="sm">바뀐 칸 {changes.length}개를 저장해요</p>
          <ul className="sm" aria-label="바뀐 칸 요약">
            {changes.map((c) => (
              <li key={`${c.id}:${c.act}`}>{labels.get(c.id) ?? c.id} {actLabel(c.act)} {c.on ? '켜짐' : '꺼짐'}</li>
            ))}
          </ul>
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={() => setConfirm(false)}>취소</button>
            <button type="button" className="btn btn--primary" aria-label="저장 확인" disabled={saving} onClick={() => void save()}>
              {saving ? '저장 중…' : '저장'}
            </button>
          </div>
        </div>
      </Modal>
    </Card>
  );
}
