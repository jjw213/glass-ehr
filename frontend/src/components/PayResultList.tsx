import { Fragment, useState } from 'react';
import { Actions, Badge } from './ui';
import { INSURANCE_LABEL, netPay, TAX_ADJUST_CODES, type CalcAdjustment, type CalcEmpResult } from '../api/payRuns';

const won = (n: number) => `${n.toLocaleString('ko-KR')}원`;
interface Who { empId: number; name: string | null; empNo: string | null }
/** 금액 조정(2026-12-30): 항목 줄의 '조정'으로 연다. amount 는 지금 계산값(미계산이면 null). */
export interface AdjustTarget { empId: number; itemCode: string; itemName: string; amount: number | null }
interface AdjustProps {
  adjustments?: CalcAdjustment[];
  onAdjust?: (t: AdjustTarget) => void;
  onUnadjust?: (empId: number, itemCode: string) => void;
}

/**
 * 급여 차수 › 계산 결과 목록(2026-12-28). 사원별 지급·공제·실지급액 한 줄, '상세'를 누르면 그 줄 아래로 펼쳐 지급 항목·공제(소득세·
 * 4대보험·공제 항목)·회사 부담·경고를 보이고 다시 누르면 접는다. 여러 사원을 함께 펼칠 수 있다.
 * 공제 합계 = 소득세 + 지방소득세 + 4대보험 근로자 공제 + 공제 항목. 세액을 계산하지 못한 사원은 '세액 미계산'으로 표시하고 0으로 센다.
 */
export function PayResultList({ results, targets, showNotes, onDefer, busy, adjustments, onAdjust, onUnadjust }: AdjustProps & {
  onDefer?: (empId: number) => void; busy?: boolean; results: CalcEmpResult[]; targets: Who[]; showNotes: boolean;
}) {
  const [open, setOpen] = useState<Set<number>>(() => new Set());
  const toggle = (empId: number) => setOpen((cur) => {
    const next = new Set(cur);
    if (next.has(empId)) next.delete(empId); else next.add(empId);
    return next;
  });
  const who = (empId: number) => targets.find((t) => t.empId === empId);
  const nameOf = (empId: number) => who(empId)?.name ?? `사원 ${empId}`;
  const total = results.reduce((a, r) => { const n = netPay(r); return { gross: a.gross + r.gross, ded: a.ded + n.deduction, net: a.net + n.net }; },
    { gross: 0, ded: 0, net: 0 });
  return (
    <>
      {onDefer && results.some(r => netPay(r).net < 0) && <p className="muted sm">
        근로기준법 제43조에 따라 법령 또는 단체협약에 공제 근거가 있는지 확인해 주세요. 이월액은 다음 정기 급여부터 자동 회수해요.
      </p>}
      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="계산 결과">
          <thead><tr><th>사원</th><th>지급 합계</th><th>공제 합계</th><th>실지급액</th><th>경고</th><th /></tr></thead>
          <tbody>
            {results.map((r) => {
              const n = netPay(r);
              const warns = r.warnings.filter((w) => !w.note).length;
              const notes = r.warnings.filter((w) => w.note).length;
              const expanded = open.has(r.empId);
              return (
                <Fragment key={r.empId}>
                <tr>
                  <td className="table__main">{nameOf(r.empId)} <span className="muted sm">{who(r.empId)?.empNo ?? ''}</span>
                    {r.warnings.some((w) => w.code === 'UNPAID_LEAVE_MONTH') && <> <Badge>휴직(무급)</Badge></>}
                    {(adjustments ?? []).some((a) => a.empId === r.empId) && <> <Badge tone="blue">조정</Badge></>}
                  </td>
                  <td data-label="지급 합계">{won(r.gross)}</td>
                  <td data-label="공제 합계">{won(n.deduction)}{n.taxMissing && <> <Badge tone="amber">세액 미계산</Badge></>}</td>
                  <td data-label="실지급액"><strong>{won(n.net)}</strong>
                    {!!r.carryBalance && <div className="muted sm">공제 이월 잔액 {won(r.carryBalance)}</div>}
                  </td>
                  <td data-label="경고">{warns > 0 ? <Badge tone="amber">경고 {warns}</Badge> : '—'}{showNotes && notes > 0 && <> <Badge>확인 {notes}</Badge></>}</td>
                  <td className="btn-row code-table__actions">
                    <Actions primary={onDefer && n.net < 0 && <button type="button" className="btn btn--primary" disabled={busy}
                      onClick={() => onDefer(r.empId)}>부족액 이월</button>}>
                    <button type="button" className="glass pill" aria-expanded={expanded} onClick={() => toggle(r.empId)}>
                      {expanded ? '접기' : '상세'}
                    </button>
                    </Actions>
                  </td>
                </tr>
                {expanded && (
                  <tr className="pay-result__detail">
                    <td colSpan={6}><PayResultDetail r={r} showNotes={showNotes} name={nameOf(r.empId)} busy={busy}
                      adjustments={(adjustments ?? []).filter((a) => a.empId === r.empId)} onAdjust={onAdjust} onUnadjust={onUnadjust} /></td>
                  </tr>
                )}
                </Fragment>
              );
            })}
          </tbody>
          <tfoot>
            <tr><td className="table__main"><strong>합계 {results.length}명</strong></td><td data-label="지급 합계">{won(total.gross)}</td>
              <td data-label="공제 합계">{won(total.ded)}</td><td data-label="실지급액"><strong>{won(total.net)}</strong></td><td /><td /></tr>
          </tfoot>
        </table>
      </div>
    </>
  );
}

function PayResultDetail({ r, showNotes, name, busy, adjustments = [], onAdjust, onUnadjust }: AdjustProps & {
  r: CalcEmpResult; showNotes: boolean; name: string; busy?: boolean;
}) {
  const n = netPay(r);
  const adjusted = (code: string) => adjustments.find((a) => a.itemCode === code);
  /** 줄 끝 조정 칸: 조정됐으면 배지·취소, 아니면 '조정'. 조정 권한이 없으면 배지만. */
  const adjustCell = (itemCode: string, itemName: string, amount: number | null) => {
    const a = adjusted(itemCode);
    if (!onAdjust) return a ? <td data-label="조정"><Badge tone="blue">조정됨</Badge></td> : null;
    return (
      <td className="btn-row code-table__actions">
        <Actions>
          {a && <Badge tone="blue">조정됨</Badge>}
          {a && onUnadjust && <button type="button" className="btn btn--ghost btn--chip" disabled={busy}
            onClick={() => onUnadjust(r.empId, itemCode)}>조정 취소</button>}
          <button type="button" className="btn btn--ghost btn--chip" disabled={busy} aria-label={`${itemName} 금액 조정`}
            onClick={() => onAdjust({ empId: r.empId, itemCode, itemName, amount })}>조정</button>
        </Actions>
      </td>
    );
  };
  const extraTh = onAdjust || adjustments.length > 0 ? <th /> : null;
  const insured = r.insurances.filter((i) => i.employeeAmount !== 0 || i.insurance !== 'INDUSTRIAL_ACCIDENT');
  return (
    <div className="section-stack pay-result__body" aria-label={`${name} 급여 상세`}>
      <p className="sm">지급 {won(r.gross)} · 공제 {won(n.deduction)} · <strong>실지급 {won(n.net)}</strong>
        <span className="muted"> (과세 {won(r.taxable)} · 비과세 {won(r.nontax)})</span></p>
      {r.warnings.some((w) => !w.note) && (
        <ul className="notice-list" aria-label="계산 경고">
          {r.warnings.filter((w) => !w.note).map((w, i) => <li key={i}><Badge tone="amber">경고</Badge> {w.itemCode ? `${w.itemName ?? w.itemCode}: ` : ''}{w.message}</li>)}
        </ul>
      )}
      {showNotes && r.warnings.some((w) => w.note) && (
        <ul aria-label="확인 사항" className="notice-list muted sm">
          {r.warnings.filter((w) => w.note).map((w, i) => <li key={i}><Badge>확인</Badge> {w.itemCode ? `${w.itemName ?? w.itemCode}: ` : ''}{w.message}</li>)}
        </ul>
      )}
      <h4 className="sm">지급</h4>
      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="지급 항목">
          <thead><tr><th>항목</th><th>금액</th><th>비과세</th><th>계산 근거</th>{extraTh}</tr></thead>
          <tbody>
            {r.lines.map((l) => (
              <tr key={l.itemCode}>
                <td className="table__main">{l.itemName} <span className="muted sm">{l.itemCode}</span></td>
                <td data-label="금액">{won(l.amount)}</td>
                <td data-label="비과세">{won(l.nontax)}</td>
                <td data-label="계산 근거" className="sm">{l.basis}</td>
                {adjustCell(l.itemCode, l.itemName, l.amount)}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <h4 className="sm">공제</h4>
      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="공제 항목">
          <thead><tr><th>항목</th><th>금액</th><th>계산 근거</th>{extraTh}</tr></thead>
          <tbody>
            <tr>
              <td className="table__main">소득세</td>
              <td data-label="금액">{r.incomeTax == null ? <Badge tone="amber">미계산</Badge> : won(r.incomeTax)}</td>
              <td data-label="계산 근거" className="sm">{r.taxBasis ?? ''}</td>
              {adjustCell(TAX_ADJUST_CODES.income, '소득세', r.incomeTax ?? null)}
            </tr>
            <tr>
              <td className="table__main">지방소득세</td>
              <td data-label="금액">{r.localTax == null ? <Badge tone="amber">미계산</Badge> : won(r.localTax)}</td>
              <td data-label="계산 근거" className="sm">소득세 계산 근거에 함께 적었어요</td>
              {adjustCell(TAX_ADJUST_CODES.local, '지방소득세', r.localTax ?? null)}
            </tr>
            {insured.map((i) => (
              <tr key={i.insurance}>
                <td className="table__main">{INSURANCE_LABEL[i.insurance] ?? i.insurance} {i.exempt && <Badge tone="blue">적용 제외</Badge>}</td>
                <td data-label="금액">{won(i.employeeAmount)}{i.settleAmount !== 0 && <span className="muted sm"> (정산 {won(i.settleAmount)} 포함)</span>}</td>
                <td data-label="계산 근거" className="sm">{i.basis}</td>
                {onAdjust ? adjustCell(i.insurance, INSURANCE_LABEL[i.insurance] ?? i.insurance, i.employeeAmount) : extraTh && <td />}
              </tr>
            ))}
            {(r.deductions ?? []).map((d) => (
              <tr key={`d-${d.itemCode}`}>
                <td className="table__main">{d.itemName} <span className="muted sm">{d.itemCode}</span></td>
                <td data-label="금액">{won(d.amount)}</td>
                <td data-label="계산 근거" className="sm">{d.basis}</td>
                {adjustCell(d.itemCode, d.itemName, d.amount)}
              </tr>
            ))}
          </tbody>
          <tfoot><tr><td className="table__main"><strong>공제 합계</strong></td><td data-label="금액"><strong>{won(n.deduction)}</strong></td><td />{extraTh && <td />}</tr></tfoot>
        </table>
      </div>
      {r.insurances.some((i) => i.employerAmount > 0) && (
        <>
          <h4 className="sm">회사 부담 4대보험</h4>
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="회사 부담">
              <thead><tr><th>보험</th><th>적용 기준</th><th>회사 부담</th></tr></thead>
              <tbody>
                {r.insurances.filter((i) => i.employerAmount > 0).map((i) => (
                  <tr key={i.insurance}>
                    <td className="table__main">{INSURANCE_LABEL[i.insurance] ?? i.insurance}</td>
                    <td data-label="적용 기준">{won(i.baseApplied)}</td>
                    <td data-label="회사 부담">{won(i.employerAmount)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </div>
  );
}
