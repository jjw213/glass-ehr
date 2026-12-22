import { useCallback, useEffect, useState } from 'react';
import { LuFileCheck, LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Modal } from './ui';
import {
  contractDeliveryApi as defaultApi, DELIVERY_STATUS_LABEL, type ContractBrief, type ContractDelivery, type ContractDeliveryApi,
} from '../api/contractDeliveries';
import { shortDateTime } from '../api/overtime';

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/**
 * 인사기록카드 > 근로계약 탭의 근로계약서 교부(#296). 계약마다 서면 교부일·전자 교부 상태(확인 대기·확인 완료, 확인 시각·IP·기기)를
 * 보여 주고, 교부일이 없는 계약은 전자 교부한다. 직원이 확인하면 확인일이 교부일로 기록된다. 종이 교부일 수동 입력은 기존 API 그대로.
 */
export function ContractDeliverySection({ empId, canWrite, api = defaultApi }: {
  empId: number; canWrite: boolean; api?: ContractDeliveryApi;
}) {
  const [contracts, setContracts] = useState<ContractBrief[] | null>(null);
  const [deliveries, setDeliveries] = useState<ContractDelivery[]>([]);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    Promise.all([api.contracts(empId), api.ofEmployee(empId)]).then(([c, d]) => {
      if (alive) { setContracts(c); setDeliveries(d); }
    }, (e: unknown) => { if (alive) { setContracts([]); setMsg({ ok: false, text: errorOf(e, '근로계약을 불러오지 못했어요') }); } });
    return () => { alive = false; };
  }, [api, empId, reload]);

  const deliver = async (c: ContractBrief) => {
    setBusy(true); setMsg(null);
    try {
      await api.deliver(c.contractId);
      setMsg({ ok: true, text: '근로계약서를 전자 교부했어요. 직원이 확인하면 교부일이 기록돼요' });
      setReload((n) => n + 1);
    } catch (e) { setMsg({ ok: false, text: errorOf(e, '전자 교부하지 못했어요') }); } finally { setBusy(false); }
  };

  const active = (contractId: number) => deliveries.find((d) => d.contractId === contractId && d.status !== 'VOID');

  return (
    <section className="section-stack" aria-label="근로계약서 교부">
      <h3 className="sm">근로계약서 교부</h3>
      {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
      {contracts === null ? <p className="muted">불러오는 중…</p> : contracts.length === 0 ? <p className="muted">등록된 근로계약이 없어요</p> : (
        <div className="table-wrap">
          <table className="emp-table table--cards">
            <thead><tr><th>계약기간</th><th>체결일</th><th>교부일</th><th>전자 교부</th><th aria-label="동작" /></tr></thead>
            <tbody>
              {contracts.map((c) => {
                const d = active(c.contractId);
                return (
                  <tr key={c.contractId}>
                    <td data-label="계약기간">{c.startDate} ~ {c.endDate ?? '기간의 정함 없음'}</td>
                    <td data-label="체결일" className="num">{c.contractDate}</td>
                    <td data-label="교부일" className="num">{c.writtenDeliveredDate ?? '-'}</td>
                    <td data-label="전자 교부">
                      {d ? (
                        <>
                          <Badge tone={d.status === 'CONFIRMED' ? 'green' : 'amber'}>{DELIVERY_STATUS_LABEL[d.status]}</Badge>
                          <span className="muted sm"> 교부 {shortDateTime(d.deliveredAt)}
                            {d.confirmedAt ? ` · 확인 ${shortDateTime(d.confirmedAt)} · ${d.confirmIp ?? '-'} · ${d.confirmDevice ?? '-'}` : ` · 재알림 ${d.remindCount}회`}
                          </span>
                        </>
                      ) : '-'}
                    </td>
                    <td data-label="동작">
                      {canWrite && !c.writtenDeliveredDate && !d && (
                        <Actions primary={<button className="btn btn--primary" type="button" disabled={busy} onClick={() => void deliver(c)}>전자 교부</button>} />
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

/** 인사정보 머리의 '근로계약서 미확인' 버튼과 미확인자 목록(#296). 재알림은 서버 배치가 3일 간격으로 보낸다. */
export function PendingDeliveriesButton({ api = defaultApi }: { api?: ContractDeliveryApi }) {
  const [open, setOpen] = useState(false);
  const [rows, setRows] = useState<ContractDelivery[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    setRows(null); setError(null);
    api.pending().then(setRows, (e: unknown) => { setRows([]); setError(errorOf(e, '미확인 목록을 불러오지 못했어요')); });
  }, [api]);

  return (
    <>
      <button className="glass pill" type="button" onClick={() => { setOpen(true); load(); }}><LuFileCheck /> 근로계약서 미확인</button>
      <Modal open={open} onClose={() => setOpen(false)} title="근로계약서 미확인자">
        <div className="section-stack">
          <Actions><button className="glass pill" type="button" onClick={load} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button></Actions>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          {rows === null ? <p className="muted">불러오는 중…</p> : rows.length === 0 ? <p className="muted">확인을 기다리는 근로계약서가 없어요</p> : (
            <div className="table-wrap">
              <table className="emp-table table--cards">
                <thead><tr><th>사원</th><th>계약 시작일</th><th>교부</th><th>열람</th><th>재알림</th></tr></thead>
                <tbody>
                  {rows.map((r) => (
                    <tr key={r.deliveryId}>
                      <td data-label="사원">{r.empName ?? '-'} <span className="muted sm">{r.empNo ?? ''}</span></td>
                      <td data-label="계약 시작일" className="num">{r.startDate ?? '-'}</td>
                      <td data-label="교부" className="num">{shortDateTime(r.deliveredAt)}</td>
                      <td data-label="열람">{r.firstViewedAt ? shortDateTime(r.firstViewedAt) : '안 열어 봄'}</td>
                      <td data-label="재알림" className="num">{r.remindCount}회 · 최근 {shortDateTime(r.lastNotifiedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </Modal>
    </>
  );
}
