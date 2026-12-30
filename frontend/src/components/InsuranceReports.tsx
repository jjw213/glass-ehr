import { useEffect, useState } from 'react';
import { saveFile } from '../api/employeeImport';
import { LEAVE_INSURANCE_LABEL } from '../api/insuranceLeave';
import { REPORT_STATES, REPORT_TYPES, reportsApi, type ReportItem, type ReportsApi, type Review } from '../api/insuranceReports';
import { Actions, Badge, DateField, Modal, won } from './ui';

const units = { ANNUAL: '연봉', MONTHLY: '월급', DAILY: '일급', HOURLY: '시급', BASE: '신고 기준' };
const qualifications = { ACQUIRED: '취득', LOST: '상실', EXEMPT: '적용 제외' };
const options = (labels: Record<string, string>) => Object.entries(labels).map(([v, text]) => <option key={v} value={v}>{text}</option>);

export function InsuranceReports({ api = reportsApi, canWrite, toast, today }: {
  api?: ReportsApi; canWrite: boolean; toast: (message: string) => void; today: string;
}) {
  const [rows, setRows] = useState<ReportItem[]>([]);
  const [filters, setFilters] = useState({ insurance: '', site: '', type: '' });
  const [editing, setEditing] = useState<ReportItem | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  useEffect(() => {
    let alive = true;
    setLoading(true);
    setError('');
    api.list().then((items) => { if (alive) setRows(items); }, (e) => {
      if (alive) setError(e instanceof Error ? e.message : '신고 목록을 불러오지 못했어요');
    }).finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, [api, reload]);

  const sites = Object.fromEntries(rows.map((r) => [r.site, r.siteName ? `${r.siteName} (${r.site})` : r.site]));
  const visible = rows.filter(({ key, site }) => (!filters.insurance || filters.insurance === key.insurance)
    && (!filters.type || filters.type === key.kind) && (!filters.site || filters.site === site));
  const run = async (work: () => Promise<void>) => {
    setBusy(true);
    try { await work(); } catch (e) { toast(e instanceof Error ? e.message : '처리하지 못했어요'); }
    finally { setBusy(false); }
  };
  const save = async ({ key, status, reportDate, receipt, reportCase, employeeCount }: Review) => {
    await api.save({ key, status, reportDate, receipt: receipt?.trim() || null, reportCase, employeeCount });
    setEditing(null);
    setReload((n) => n + 1);
    toast('신고 결과를 저장했어요');
  };
  const download = async () => {
    const params = new URLSearchParams(Object.entries(filters).filter(([, v]) => v));
    saveFile(await api.export(params));
  };
  const filter = (key: keyof typeof filters, label: string, labels: Record<string, string>) => (
    <label className="field"><span className="field__label">{label}</span>
      <select className="input" value={filters[key]} onChange={(e) => setFilters({ ...filters, [key]: e.target.value })}>
        <option value="">전체</option>{options(labels)}
      </select>
    </label>
  );
  return <div className="section-stack">
    <p className="muted sm">확정 발령과 보수 이력을 보험별로 검토해요. 일반 상용근로자 기준이에요. 결과 기록에서 대상 조건을 확인하고 저장하면 신고 대상과 기한을 다시 계산해요.
      필수 항목은 서식 점검용이며 미확인 기한은 공단에 확인해 주세요.
      휴직 제안 적용과 신고일 일괄 입력은 휴직 신고 탭에서 할 수 있어요. 내려받은 CSV는 내부 확인용이에요.</p>
    <div className="form__row">
      {filter('insurance', '보험', LEAVE_INSURANCE_LABEL)}{filter('site', '사업장', sites)}{filter('type', '신고 유형', REPORT_TYPES)}
    </div>
    <Actions primary={<button className="btn btn--primary" disabled={busy || loading || !!error || !visible.length}
      onClick={() => void run(download)}>내부 확인용 내려받기</button>}>
      <button className="glass pill" disabled={busy || loading} onClick={() => setReload((n) => n + 1)}>새로 고침</button>
    </Actions>
    {error ? <p role="alert">{error}</p> : loading ? <p>조회 중</p> : !visible.length ? <p>신고 후보가 없어요</p> :
      <div className="table-wrap"><table className="code-table table--cards" aria-label="통합 신고 목록">
        <thead><tr><th>사원</th><th>사업장</th><th>보험·유형</th><th>발생일</th><th>자격·보수</th><th>확인 사항</th><th>신고 기한</th><th>상태</th><th>신고일</th><th>접수 결과</th><th /></tr></thead>
        <tbody>{visible.map((r) => <tr key={JSON.stringify(r.key)}>
          <td className="table__main" style={{ whiteSpace: 'nowrap' }}>{r.empName} {r.empNo}</td>
          <td data-label="사업장">{r.siteName ?? r.site}</td>
          <td data-label="보험·유형">{LEAVE_INSURANCE_LABEL[r.key.insurance]} {REPORT_TYPES[r.key.kind]}
            {r.target && <div><Badge>{r.target}</Badge></div>}</td>
          <td data-label="발생일">{r.occurred}</td>
          <td data-label="자격·보수" style={{ whiteSpace: 'nowrap' }}>{r.qualification ? qualifications[r.qualification] : '미등록'}
            {r.amount != null && r.unit && ` · ${units[r.unit]} ${won(r.amount)}`}</td>
          <td data-label="확인 사항" style={{ maxWidth: '100%', overflowWrap: 'anywhere' }}>{r.missing ?? '—'}
            {r.required && <details><summary>필수 항목</summary><p style={{ whiteSpace: 'normal', overflowWrap: 'anywhere' }}>{r.required}</p></details>}</td>
          <td data-label="신고 기한">{r.deadline ?? (r.target === '비대상' || r.target === '선택' ? '—' : '미확인')}
            {r.deadline && r.deadline < today && !r.reportDate && r.status !== 'EXCLUDED' && <Badge tone="red">기한 지남</Badge>}</td>
          <td data-label="상태">{REPORT_STATES[r.status]}</td>
          <td data-label="신고일">{r.reportDate ?? '—'}</td>
          <td data-label="접수 결과" style={{ overflowWrap: 'anywhere', maxWidth: '100%' }}>{r.receipt ?? '—'}</td>
          <td className="btn-row">{canWrite && <button className="glass pill" disabled={busy} onClick={() => setEditing(r)}>결과 기록</button>}</td>
        </tr>)}</tbody>
      </table></div>}
    {editing && <Modal open title="신고 결과 기록" locked={busy} onClose={() => setEditing(null)}>
      <div className="section-stack">
        <p>{editing.empName} ({editing.empNo}) · {LEAVE_INSURANCE_LABEL[editing.key.insurance]} {REPORT_TYPES[editing.key.kind]} · {editing.occurred}</p>
        {editing.missing && <p>{editing.missing}</p>}
        {editing.required && <p>필수 항목 · {editing.required}</p>}
        <label className="field"><span className="field__label">상태</span>
          <select className="input" value={editing.status} onChange={(e) => setEditing({ ...editing, status: e.target.value as Review['status'] })}>{options(REPORT_STATES)}</select>
        </label>
        {editing.choices && Object.keys(editing.choices).length > 0 && <>
          {editing.key.insurance === 'NATIONAL_PENSION' && (editing.key.kind === 'WAGE' || editing.key.kind === 'BASE') &&
            <p>기준소득월액 {editing.base == null ? '미등록' : won(editing.base)} · 변경 금액 {editing.amount != null && editing.unit ? units[editing.unit] + ' ' + won(editing.amount) : '미등록'}</p>}
          <label className="field"><span className="field__label">대상 조건</span>
            <select className="input" value={editing.reportCase ?? ''} onChange={(e) => setEditing({ ...editing, reportCase: e.target.value || null })}>
              <option value="">이력 기준으로 검토</option>{options(editing.choices)}
            </select>
          </label>
          {editing.key.insurance === 'HEALTH' && (editing.key.kind === 'WAGE' || editing.key.kind === 'BASE') &&
            <label className="field"><span className="field__label">변경일 기준 사업장 상시근로자 수</span>
              <input className="input" type="number" min="1" max="999999999" value={editing.employeeCount ?? ''}
                onChange={(e) => setEditing({ ...editing, employeeCount: e.target.value ? Number(e.target.value) : null })} />
            </label>}
        </>}
        <label className="field"><span className="field__label">신고일 (완료 시 필수)</span>
          <DateField value={editing.reportDate ?? ''} onChange={(date) => setEditing({ ...editing, reportDate: date || null })} />
        </label>
        <label className="field"><span className="field__label">접수 결과 (개인정보 입력 금지)</span>
          <input className="input" maxLength={200} value={editing.receipt ?? ''} onChange={(e) => setEditing({ ...editing, receipt: e.target.value })} />
        </label>
        <Actions primary={<button className="btn btn--primary" disabled={busy || (editing.employeeCount != null && (!Number.isInteger(editing.employeeCount)
            || editing.employeeCount < 1 || editing.employeeCount > 999999999)) || (editing.status === 'DONE' && !editing.reportDate)}
          onClick={() => void run(() => save(editing))}>저장</button>} />
      </div>
    </Modal>}
  </div>;
}
