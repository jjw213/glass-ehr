import { useEffect, useState } from 'react';
import { LuDownload, LuRefreshCw } from 'react-icons/lu';
import {
  documentApi as defaultDocumentApi, PURPOSE_OTHER, PURPOSES, SELF_ISSUE_KINDS, SELF_ISSUE_LABEL, validatePurpose,
  type DocIssue, type DocumentApi, type SelfIssueKind,
} from '../api/documents';
import {
  contractDeliveryApi as defaultContractApi, DELIVERY_STATUS_LABEL, type ContractDelivery, type ContractDeliveryApi,
} from '../api/contractDeliveries';
import { saveFile as defaultSaveFile, type DownloadedFile } from '../api/employeeImport';
import { shortDateTime } from '../api/overtime';
import { Actions, Badge, Card, CardHead, PageHead, Segmented } from '../components/ui';

/**
 * 인사관리 > 증명서 발급(#222, 모든 사원). 재직·경력증명서를 용도를 골라 신청하면 결재 없이 바로 발급된다.
 * 문서 번호·PDF 는 서버의 문서 양식 엔진(#221)이 만들어 보관하고, 아래 '내 발급 기록'에서 다시 내려받는다.
 * 퇴직한 사원은 재직증명서를 받을 수 없고(서버 409) 경력증명서를 고른다.
 * '내 근로계약서' 탭(#296): 전자 교부된 근로계약서를 열람·내려받고 '내용을 확인했습니다'를 누른다(확인일 = 서면 교부일).
 * 확인할 계약서가 있으면 그 탭부터 연다(홈 알림에서 들어오는 경우).
 */
export function CertificatesPage() {
  return <CertificateTabs />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

const TABS = ['증명서 발급', '내 근로계약서'] as const;
type Tab = (typeof TABS)[number];

export function CertificateTabs({ api = defaultDocumentApi, contractApi = defaultContractApi, saveFile = defaultSaveFile }: {
  api?: DocumentApi; contractApi?: ContractDeliveryApi; saveFile?: (f: DownloadedFile) => void;
}) {
  const [tab, setTab] = useState<Tab>('증명서 발급');
  const [touched, setTouched] = useState(false);
  const [contracts, setContracts] = useState<ContractDelivery[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    contractApi.mine().then((l) => { if (alive) setContracts(l); }, (e: unknown) => {
      if (alive) { setContracts([]); setError(errorOf(e, '근로계약서를 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [contractApi, reload]);

  const waiting = (contracts ?? []).filter((c) => c.status === 'PENDING').length;
  useEffect(() => {
    if (!touched && waiting > 0) setTab('내 근로계약서');
  }, [touched, waiting]);

  return (
    <>
      <div className="section-stack">
        <Segmented options={TABS} value={tab} onChange={(t) => { setTouched(true); setTab(t); }} small label="증명서·근로계약서" />
        {waiting > 0 && <Badge tone="amber">확인할 근로계약서 {waiting}건</Badge>}
      </div>
      {tab === '증명서 발급'
        ? <Certificates api={api} saveFile={saveFile} />
        : <MyContracts api={contractApi} saveFile={saveFile} list={contracts} error={error} onChanged={() => setReload((n) => n + 1)} />}
    </>
  );
}

/** 내 근로계약서(#296). 열람(PDF 내려받기)하고 내용을 확인한다. 확인 시각·접속 기록은 서버가 남긴다. */
export function MyContracts({ api, saveFile, list, error, onChanged }: {
  api: ContractDeliveryApi; saveFile: (f: DownloadedFile) => void; list: ContractDelivery[] | null; error: string | null;
  onChanged: () => void;
}) {
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState<number | null>(null);

  const open = async (c: ContractDelivery) => {
    try { saveFile(await api.myPdf(c.deliveryId)); onChanged(); } catch (e) { setMsg({ ok: false, text: errorOf(e, '계약서를 열지 못했어요') }); }
  };
  const confirm = async (c: ContractDelivery) => {
    setBusy(c.deliveryId); setMsg(null);
    try {
      const done = await api.confirm(c.deliveryId);
      setMsg({ ok: true, text: `근로계약서 확인을 기록했어요 (교부일 ${done.writtenDeliveredDate ?? '-'})` });
      onChanged();
    } catch (e) { setMsg({ ok: false, text: errorOf(e, '확인을 기록하지 못했어요') }); } finally { setBusy(null); }
  };

  return (
    <>
      <PageHead title="내 근로계약서" sub="회사가 전자 문서로 보낸 근로계약서예요. 내용을 열어 보고 '내용을 확인했습니다'를 눌러 주세요" />
      <Card i={1} className="emp-list">
        <CardHead title="받은 근로계약서" right={<button className="glass pill" onClick={onChanged} aria-label="새로 고침"><LuRefreshCw /></button>} />
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
        {list === null ? <p className="muted">불러오는 중…</p> : list.length === 0 ? <p className="muted">받은 근로계약서가 없어요</p> : (
          <div className="table-wrap">
            <table className="emp-table table--cards">
              <thead><tr><th>계약기간</th><th>받은 날</th><th>상태</th><th>확인</th><th aria-label="동작" /></tr></thead>
              <tbody>
                {list.map((c) => (
                  <tr key={c.deliveryId}>
                    <td data-label="계약기간">{c.startDate ?? '-'} ~ {c.endDate ?? '기간의 정함 없음'}</td>
                    <td data-label="받은 날" className="num">{shortDateTime(c.deliveredAt)}</td>
                    <td data-label="상태"><Badge tone={c.status === 'CONFIRMED' ? 'green' : 'amber'}>{DELIVERY_STATUS_LABEL[c.status]}</Badge></td>
                    <td data-label="확인" className="num">{c.confirmedAt ? shortDateTime(c.confirmedAt) : '-'}</td>
                    <td data-label="동작">
                      <Actions primary={c.status === 'PENDING'
                        ? <button className="btn btn--primary" type="button" disabled={busy !== null} onClick={() => void confirm(c)}>내용을 확인했습니다</button>
                        : undefined}>
                        <button className="glass pill" type="button" onClick={() => void open(c)} aria-label="근로계약서 열기"><LuDownload /> 열기</button>
                      </Actions>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

export function Certificates({ api = defaultDocumentApi, saveFile = defaultSaveFile }: {
  api?: DocumentApi; saveFile?: (f: DownloadedFile) => void;
}) {
  const [kind, setKind] = useState<SelfIssueKind>('EMPLOYMENT_CERT');
  const [choice, setChoice] = useState<string>(PURPOSES[0]);
  const [custom, setCustom] = useState('');
  const [mine, setMine] = useState<DocIssue[] | null>(null);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.myIssues().then((l) => { if (alive) setMine(l); }, (e: unknown) => {
      if (alive) { setMine([]); setMsg({ ok: false, text: errorOf(e, '발급 기록을 불러오지 못했어요') }); }
    });
    return () => { alive = false; };
  }, [api, reload]);

  const pdf = async (i: DocIssue) => {
    try {
      saveFile(await api.myPdf(i.issueId));
    } catch (e) { setMsg({ ok: false, text: errorOf(e, 'PDF를 내려받지 못했어요') }); }
  };

  const submit = async () => {
    const purpose = choice === PURPOSE_OTHER ? custom : choice;
    const error = validatePurpose(purpose);
    if (error) { setMsg({ ok: false, text: error }); return; }
    setBusy(true); setMsg(null);
    try {
      const issued = await api.selfIssue(kind, purpose.trim());
      setMsg({ ok: true, text: `${issued.kindLabel}를 발급했어요. 문서 번호 ${issued.docNo}` });
      setReload((n) => n + 1);
      await pdf(issued);
    } catch (e) { setMsg({ ok: false, text: errorOf(e, '증명서를 발급하지 못했어요') }); } finally { setBusy(false); }
  };

  return (
    <>
      <PageHead title="증명서 발급" sub="재직·경력증명서를 용도를 골라 바로 발급받아요. 발급 기록과 문서 번호가 남아요" />
      <Card i={1}>
        <CardHead title="새 발급" />
        <form className="form" onSubmit={(e) => { e.preventDefault(); void submit(); }} noValidate aria-label="증명서 발급">
          <label className="field">
            <span className="field__label">문서</span>
            <select className="input" value={kind} onChange={(e) => setKind(e.target.value as SelfIssueKind)} disabled={busy}>
              {SELF_ISSUE_KINDS.map((k) => <option key={k} value={k}>{SELF_ISSUE_LABEL[k]}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field__label">용도</span>
            <select className="input" value={choice} onChange={(e) => setChoice(e.target.value)} disabled={busy}>
              {[...PURPOSES, PURPOSE_OTHER].map((p) => <option key={p} value={p}>{p}</option>)}
            </select>
          </label>
          {choice === PURPOSE_OTHER && (
            <label className="field">
              <span className="field__label">용도 직접 입력</span>
              <input className="input" value={custom} onChange={(e) => setCustom(e.target.value)} maxLength={200} disabled={busy} />
            </label>
          )}
          <Actions primary={<button className="btn btn--primary" type="submit" disabled={busy}>발급</button>} />
        </form>
        {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
      </Card>
      <Card i={2} className="emp-list">
        <CardHead title="내 발급 기록" right={<button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>} />
        {mine === null ? <p className="muted">불러오는 중…</p> : mine.length === 0 ? <p className="muted">발급받은 문서가 없어요</p> : (
          <table className="emp-table">
            <thead><tr><th>문서 번호</th><th>문서</th><th>용도</th><th>발급</th><th>PDF</th></tr></thead>
            <tbody>
              {mine.map((i) => (
                <tr key={i.issueId}>
                  <td className="num">{i.docNo}</td>
                  <td>{i.kindLabel}</td>
                  <td>{i.purpose ?? '-'}</td>
                  <td className="num">{shortDateTime(i.issuedAt)}</td>
                  <td>
                    <button className="glass pill" type="button" onClick={() => void pdf(i)} aria-label={`${i.docNo} 내려받기`}><LuDownload /></button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>
    </>
  );
}
