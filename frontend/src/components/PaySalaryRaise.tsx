import { useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Actions, Badge, Card, CardHead, DateField, MoneyInput, Segmented } from './ui';
import { EmployeePicker } from './EmployeePicker';
import { RAISE_UNITS, ROUNDING_LABEL, type Rounding } from '../api/paySalaryTables';
import { validateSim, type PaySalaryRaiseApi, type SimRequest, type Simulation } from '../api/paySalaryRaise';

/**
 * 사원 급여 정보 > 인상 시뮬레이션 (#514). 대상(비우면 적용일 재직 전원)·인상률 또는 금액으로 적용일 전날 임금 대비 인상액과
 * 인건비(회사 부담 4대보험 추정 포함) 증감을 미리 본다. 저장하지 않고, '승인·반영'을 눌러야 미리본 금액 그대로 임금 이력에 들어간다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const won = (n: number | null | undefined) => (n == null ? '—' : `${n.toLocaleString('ko-KR')}원`);
const signed = (n: number) => `${n > 0 ? '+' : ''}${n.toLocaleString('ko-KR')}원`;
const RAISE_KIND = ['율(%)', '금액(원)'] as const;
type RaiseKind = typeof RAISE_KIND[number];

interface Form { effectiveFrom: string; empIds: number[]; kind: RaiseKind; value: string; unit: number; rounding: Rounding; reason: string }

export function PaySalaryRaise({ api, today, toast, canWrite, tabs }: {
  api: PaySalaryRaiseApi; today: string; toast: (t: string) => void; canWrite: boolean; tabs: ReactNode;
}) {
  const [form, setForm] = useState<Form>({ effectiveFrom: today, empIds: [], kind: '율(%)', value: '', unit: 1, rounding: 'DOWN', reason: '' });
  const [sim, setSim] = useState<Simulation | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const revision = useRef(0);

  const patch = (p: Partial<Form>) => { revision.current += 1; setForm((f) => ({ ...f, ...p })); setSim(null); };
  const request = (expected: Simulation | null): SimRequest => ({
    effectiveFrom: form.effectiveFrom, targets: form.empIds.map((empId) => ({ empId })),
    mode: form.kind === '율(%)' ? 'RATE' : 'AMOUNT', value: form.value.trim() === '' ? NaN : Number(form.value.replace(/,/g, '')),
    unit: form.unit, rounding: form.rounding, reason: form.reason.trim() || null,
    expectedAfterTotal: expected?.totals.afterAnnual ?? null, previewToken: expected?.previewToken ?? null,
  });

  const preview = async (ev: FormEvent) => {
    ev.preventDefault();
    const req = request(null);
    const err = validateSim(req);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    const rev = revision.current;
    try {
      const s = await api.simulate(req);
      if (rev === revision.current) setSim(s);
    } catch (ex) {
      if (rev === revision.current) setError(errText(ex, '미리보기를 만들지 못했어요'));
    } finally { setBusy(false); }
  };
  const apply = async () => {
    if (!sim) return;
    setBusy(true);
    try {
      const r = await api.apply(request(sim));
      toast(`${r.count}명의 임금 이력에 반영했어요`);
      setSim(null);
    } catch (ex) { setError(errText(ex, '반영하지 못했어요')); } finally { setBusy(false); }
  };

  const t = sim?.totals;
  return (
    <Card i={1}>
      <CardHead title={tabs} />
      <form className="section-stack" onSubmit={(e) => void preview(e)} noValidate aria-label="인상 시뮬레이션">
        <p className="muted sm" role="note">미리보기는 저장하지 않아요. 승인·반영을 눌러야 미리본 금액으로 사원 임금 이력에 새 적용 기간이 들어가요(급여표 따름·일급·시급 사원은 제외).</p>
        <div className="form">
          <Field label="적용 시작일"><DateField value={form.effectiveFrom} onChange={(v) => patch({ effectiveFrom: v })} /></Field>
          <EmployeePicker label="대상 사원(비우면 재직 전원)" value={form.empIds} onChange={(ids) => patch({ empIds: ids })} employedOn={form.effectiveFrom} />
          <Segmented small options={RAISE_KIND} value={form.kind} onChange={(k) => patch({ kind: k, value: '' })} label="인상 방식" />
          {form.kind === '율(%)' ? (
            <>
              <Field label="인상률(%)"><input className="input num" inputMode="decimal" value={form.value} onChange={(e) => patch({ value: e.target.value })} /></Field>
              <Field label="맺음 단위">
                <select className="input" value={form.unit} onChange={(e) => patch({ unit: Number(e.target.value) })}>
                  {RAISE_UNITS.map((u) => <option key={u} value={u}>{u.toLocaleString('ko-KR')}원</option>)}
                </select>
              </Field>
              <Field label="맺음 방식">
                <select className="input" value={form.rounding} onChange={(e) => patch({ rounding: e.target.value as Rounding })}>
                  {Object.entries(ROUNDING_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
                </select>
              </Field>
            </>
          ) : (
            <Field label="인상 금액(원, 연봉은 연 금액·월급은 월 금액에 더함)">
              <MoneyInput allowNegative value={form.value === '' ? null : Number(form.value)} onChange={(v) => patch({ value: v })} />
            </Field>
          )}
          <Field label="변경 사유"><input className="input" maxLength={200} placeholder="연봉 인상" value={form.reason} onChange={(e) => patch({ reason: e.target.value })} /></Field>
        </div>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <Actions primary={canWrite && <button type="button" className="btn btn--primary" disabled={busy || !sim || sim.rows.length === 0} onClick={() => void apply()}>승인·반영</button>}>
          <button type="submit" className="btn btn--ghost" disabled={busy}>미리보기</button>
        </Actions>
        {sim && t && (
          <div className="section-stack" aria-label="시뮬레이션 결과">
            {(sim.warnings.length > 0 || sim.skipped.length > 0) && (
              <ul className="notice-list">
                {sim.warnings.map((w) => <li key={w}><Badge tone="amber">확인</Badge> {w}</li>)}
                {sim.skipped.map((s) => <li key={s.empId}><Badge>제외</Badge> {s.empName}({s.empNo}) — {s.reason}</li>)}
              </ul>
            )}
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="인상 합계">
                <thead><tr><th>구분({t.count}명, 연 환산)</th><th>인상 전</th><th>인상 후</th><th>증감</th></tr></thead>
                <tbody>
                  <tr><td className="table__main">임금(기본 + 고정 수당)</td><td data-label="인상 전" className="num nowrap">{won(t.beforeAnnual)}</td><td data-label="인상 후" className="num nowrap">{won(t.afterAnnual)}</td><td data-label="증감" className="num nowrap">{signed(t.annualIncrease)}</td></tr>
                  <tr><td className="table__main">회사 부담 4대보험(추정)</td><td data-label="인상 전" className="num nowrap">{won(t.employerBefore)}</td><td data-label="인상 후" className="num nowrap">{won(t.employerAfter)}</td><td data-label="증감" className="num nowrap">{signed(t.employerAfter - t.employerBefore)}</td></tr>
                  <tr><td className="table__main">인건비 합계</td><td data-label="인상 전" className="num nowrap">{won(t.laborBefore)}</td><td data-label="인상 후" className="num nowrap">{won(t.laborAfter)}</td><td data-label="증감" className="num nowrap">{signed(t.laborIncrease)}</td></tr>
                </tbody>
              </table>
            </div>
            <p className="muted sm" role="note">회사 부담은 월 환산 임금을 기준 금액으로 적용일이 속한 달의 법령 기준값과 자격 이력으로 추정해요(산재보험·퇴직급여 제외).</p>
            {sim.rows.length === 0 ? <p className="muted code-empty">인상할 대상 사원이 없어요</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="사원별 인상">
                  <thead><tr><th>사원</th><th>현재 임금</th><th>인상 후 임금</th><th>연 환산 인상액</th><th>인상률</th><th>인건비 증감</th></tr></thead>
                  <tbody>
                    {sim.rows.map((r) => (
                      <tr key={r.empId}>
                        <td className="table__main nowrap">{r.empName} <span className="muted sm">{r.empNo}</span></td>
                        <td data-label="현재 임금" className="num nowrap">{r.wageType === 'ANNUAL' ? '연 ' : '월 '}{won(r.beforeAmount)}</td>
                        <td data-label="인상 후 임금" className="num nowrap">{won(r.afterAmount)}</td>
                        <td data-label="연 환산 인상액" className="num nowrap">{signed(r.annualIncrease)}</td>
                        <td data-label="인상률" className="num nowrap">{r.increaseRate == null ? '—' : `${r.increaseRate}%`}</td>
                        <td data-label="인건비 증감" className="num nowrap">{signed(r.laborAfter - r.laborBefore)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}
      </form>
    </Card>
  );
}

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="field"><span className="field__label">{label}</span>{children}</label>;
}
