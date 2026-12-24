// 모듈 구독 정책 (#414). 운영자 콘솔의 '모듈 정책' 탭(전체 기본값)과 고객사 상세(고객사별 덮어쓰기)에서 같이 쓴다.
// 이 화면은 값만 저장한다. 실제 내보내기·읽기 전용·민감정보 삭제 동작은 후속 이슈가 이 값을 읽어 한다.
import { useCallback, useEffect, useState } from 'react';
import { ApiError } from '../api/types';
import {
  POLICY_LABEL, POLICY_SOURCE_LABEL, policyValueLabel, validatePolicyDays,
  type OpsApi, type OpsModulePolicy,
} from '../api/ops';
import { MODULES } from '../nav';
import { Actions, Modal } from '../components/ui';

const MODULE_LABEL: Record<string, string> = Object.fromEntries(MODULES.map((m) => [m.id, m.label]));
const rowKey = (p: { moduleId: string; policyKey: string }) => `${p.moduleId}.${p.policyKey}`;

/** tenantId 가 null 이면 전체 기본값, 있으면 그 고객사의 덮어쓰기(비우면 기본값). */
export function ModulePolicyTable({ api, tenantId, onFail }: {
  api: OpsApi; tenantId: string | null; onFail: (ex: unknown) => void;
}) {
  const [rows, setRows] = useState<OpsModulePolicy[] | null>(null);
  const [draft, setDraft] = useState<Record<string, string>>({});
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirming, setConfirming] = useState<OpsModulePolicy | null>(null);

  const initial = useCallback(
    (p: OpsModulePolicy) => (tenantId === null ? p.value : (p.tenantValue ?? '')), [tenantId]);
  // 최초 조회: 모든 행의 입력칸을 서버 값으로 채운다.
  const show = useCallback((list: OpsModulePolicy[]) => {
    setRows(list);
    setDraft(Object.fromEntries(list.map((p) => [rowKey(p), initial(p)])));
  }, [initial]);
  useEffect(() => { api.modulePolicies(tenantId).then(show, onFail); }, [api, tenantId, show, onFail]);

  if (rows === null) return <p className="muted">불러오는 중…</p>;

  const save = async (p: OpsModulePolicy) => {
    setConfirming(null);
    const raw = (draft[rowKey(p)] ?? '').trim();
    setBusy(true);
    setMsg(null);
    try {
      const list = await api.setModulePolicy(tenantId, p.moduleId, p.policyKey, raw === '' ? null : raw);
      // 한 행 저장 뒤에는 그 행의 입력칸만 서버 값으로 맞추고, 다른 행의 저장 전 입력은 그대로 둔다.
      setRows(list);
      const saved = list.find((x) => rowKey(x) === rowKey(p));
      if (saved) setDraft((d) => ({ ...d, [rowKey(p)]: initial(saved) }));
      setMsg(raw === '' ? '덮어쓰기를 비워 기본값을 따라요' : '정책을 저장했어요');
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '저장하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  const request = (p: OpsModulePolicy) => {
    const raw = (draft[rowKey(p)] ?? '').trim();
    if (tenantId === null && raw === '') { setMsg('기본값은 비울 수 없어요'); return; }
    if (p.policyKey === 'READONLY_DAYS' && raw !== '') {
      const err = validatePolicyDays(raw);
      if (err) { setMsg(err); return; }
    }
    // 저장 뒤 적용될 값이 삭제로 바뀌면 되돌릴 수 없다는 확인을 먼저 받는다.
    const after = raw === '' ? p.defaultValue : raw;
    if (p.policyKey === 'SENSITIVE_AFTER_READONLY' && after === 'DELETE' && p.value !== 'DELETE') {
      setConfirming(p);
      return;
    }
    void save(p);
  };

  const set = (p: OpsModulePolicy, v: string) => setDraft((d) => ({ ...d, [rowKey(p)]: v }));
  const label = (p: OpsModulePolicy) => `${MODULE_LABEL[p.moduleId] ?? p.moduleId} ${POLICY_LABEL[p.policyKey]}`;

  const editor = (p: OpsModulePolicy) => {
    const v = draft[rowKey(p)] ?? '';
    const inherit = tenantId !== null && (
      <option value="">기본값 따르기 ({policyValueLabel(p.policyKey, p.defaultValue)})</option>
    );
    if (p.policyKey === 'READONLY_DAYS') {
      return (
        <input className="input" inputMode="numeric" aria-label={label(p)} value={v} disabled={busy}
          placeholder={tenantId !== null ? `비우면 기본값 ${p.defaultValue}일` : undefined}
          onChange={(e) => set(p, e.target.value)} />
      );
    }
    const opts: Array<[string, string]> = p.policyKey === 'EXPORT_WITHOUT_PAYROLL'
      ? [['N', '막음'], ['Y', '허용']] : [['KEEP', '유지'], ['DELETE', '삭제']];
    return (
      <select className="input" aria-label={label(p)} value={v} disabled={busy} onChange={(e) => set(p, e.target.value)}>
        {inherit}
        {opts.map(([val, text]) => <option key={val} value={val}>{text}</option>)}
      </select>
    );
  };

  return (
    <section aria-label={tenantId === null ? '모듈 정책 기본값' : '고객사 모듈 정책'} className="stack">
      <p className="muted sm">
        {tenantId === null
          ? '모든 고객사에 적용되는 기본값이에요. 고객사 상세에서 고객사별로 덮어쓸 수 있어요.'
          : '비워 두면 전체 기본값을 따라요.'}
        {' '}지금은 값만 저장되고, 내보내기·읽기 전용·민감정보 삭제 동작은 이후에 이 값을 읽어 적용돼요.
      </p>
      {msg && <p className="badge" role="status">{msg}</p>}
      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="모듈 정책 목록">
          <thead><tr><th>모듈</th><th>정책</th><th>지금 값</th><th>출처</th><th>{tenantId === null ? '기본값' : '고객사 값'}</th><th /></tr></thead>
          <tbody>
            {rows.map((p) => (
              <tr key={rowKey(p)}>
                <td data-label="모듈">{MODULE_LABEL[p.moduleId] ?? p.moduleId}</td>
                <td className="table__main">{POLICY_LABEL[p.policyKey]}</td>
                <td data-label="지금 값"><strong>{policyValueLabel(p.policyKey, p.value)}</strong></td>
                <td data-label="출처">{POLICY_SOURCE_LABEL[p.source]}</td>
                <td data-label={tenantId === null ? '기본값' : '고객사 값'}>{editor(p)}</td>
                <td className="code-table__actions btn-row">
                  <button className="btn btn--ghost" disabled={busy} onClick={() => request(p)}
                    aria-label={`${label(p)} 저장`}>저장</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <Modal open={confirming !== null} onClose={() => setConfirming(null)} title="민감정보 삭제로 바꾸기">
        <p>
          {confirming && label(confirming)}을(를) 삭제로 바꾸면, 이후 기능이 적용될 때 읽기 전용 기간이 끝난 고객사의
          민감정보가 지워져요. 지운 정보는 되돌릴 수 없어요.
        </p>
        <Actions className="form__actions"
          primary={<button className="btn btn--primary" disabled={busy} onClick={() => confirming && void save(confirming)}>삭제로 바꾸기</button>}>
          <button className="btn btn--ghost" onClick={() => setConfirming(null)}>취소</button>
        </Actions>
      </Modal>
    </section>
  );
}
