import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { LuPlus, LuRefreshCw, LuTrash2 } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, MoneyInput, Segmented } from './ui';
import {
  RAISE_UNITS, ROUNDING_LABEL, validateVersion,
  type Overview, type PaySalaryTableApi, type Preview, type RaiseMode, type Rounding, type SalaryCell, type VersionDetail, type VersionRequest,
} from '../api/paySalaryTables';

/**
 * 사원 급여 정보 > 급여표 탭 (#513). 버전 목록 → 버전의 직급×호봉 금액표, 새 버전(직접 입력·일괄 인상)은 미리보기(변경 전후 칸·대상 사원)를
 * 확인한 뒤 저장한다. 사원이 '급여표 따름'이면 급여 계산이 그 달 유효 버전 금액을 쓰고, 아니면 개인 임금 이력이 우선이다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const won = (n: number | null | undefined) => (n == null ? '—' : `${n.toLocaleString('ko-KR')}원`);
const MODES = ['직접 입력', '일괄 인상'] as const;
type Mode = typeof MODES[number];
const RAISE_KIND = ['율(%)', '금액(원)'] as const;
type RaiseKind = typeof RAISE_KIND[number];

interface Form {
  effectiveFrom: string; note: string; mode: Mode; cells: SalaryCell[];
  baseTableId: number | null; raiseKind: RaiseKind; value: string; unit: number; rounding: Rounding;
}

export function PaySalaryTables({ api, today, toast, canWrite, canDelete, tabs }: {
  api: PaySalaryTableApi; today: string; toast: (t: string) => void; canWrite: boolean; canDelete: boolean; tabs: ReactNode;
}) {
  const [ov, setOv] = useState<Overview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [sel, setSel] = useState<VersionDetail | null>(null);
  const [form, setForm] = useState<Form | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const formRevision = useRef(0);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [deleting, setDeleting] = useState<number | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    setError(null);
    api.list().then((r) => {
      if (!alive) return;
      setOv(r);
      const latest = r.versions[r.versions.length - 1];
      if (latest) api.detail(latest.id).then((d) => { if (alive) setSel(d); }, () => undefined);
      else setSel(null);
    }, (e) => { if (alive) { setOv({ versions: [], grades: [] }); setError(errText(e, '급여표를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, reload]);

  const gradeName = (code: string) => ov?.grades.find((g) => g.code === code)?.name ?? code;
  const latest = ov?.versions[ov.versions.length - 1] ?? null;

  const open = () => {
    setForm({
      effectiveFrom: today, note: '', mode: latest ? '일괄 인상' : '직접 입력',
      cells: sel ? sel.cells.map((c) => ({ ...c })) : [{ jobGradeCode: ov?.grades[0]?.code ?? '', step: 1, amount: 0 }],
      baseTableId: latest?.id ?? null, raiseKind: '율(%)', value: '', unit: 1, rounding: 'DOWN',
    });
    setPreview(null);
    setFormError(null);
  };
  const patch = (p: Partial<Form>) => {
    formRevision.current += 1;
    setForm((f) => (f ? { ...f, ...p } : f));
    setPreview(null);
  };
  const setCell = (i: number, p: Partial<SalaryCell>) => form && patch({ cells: form.cells.map((c, j) => (j === i ? { ...c, ...p } : c)) });

  const request = (f: Form): VersionRequest => (f.mode === '일괄 인상'
    ? {
      effectiveFrom: f.effectiveFrom, note: f.note || null, cells: null,
      raise: { baseTableId: f.baseTableId ?? 0, mode: (f.raiseKind === '율(%)' ? 'RATE' : 'AMOUNT') as RaiseMode,
        value: f.value.trim() === '' ? NaN : Number(f.value.replace(/,/g, '')), unit: f.unit, rounding: f.rounding },
    }
    : { effectiveFrom: f.effectiveFrom, note: f.note || null, cells: f.cells, raise: null });

  const doPreview = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!form) return;
    const req = request(form);
    const err = validateVersion(req);
    if (err) { setFormError(err); return; }
    setBusy(true);
    setFormError(null);
    const revision = formRevision.current;
    try {
      const result = await api.preview(req);
      if (revision === formRevision.current) setPreview(result);
    } catch (ex) {
      if (revision === formRevision.current) setFormError(errText(ex, '미리보기를 만들지 못했어요'));
    } finally { setBusy(false); }
  };
  const save = async () => {
    if (!form || !preview) return;
    setBusy(true);
    try {
      const d = await api.create(request(form));
      setForm(null);
      toast('새 급여표 버전을 저장했어요');
      setSel(d);
      setReload((n) => n + 1);
    } catch (ex) { setFormError(errText(ex, '저장하지 못했어요')); } finally { setBusy(false); }
  };
  const confirmDelete = async () => {
    if (deleting == null) return;
    setBusy(true);
    try { await api.remove(deleting); toast('삭제했어요'); } catch (ex) { toast(errText(ex, '삭제하지 못했어요')); } finally {
      setDeleting(null); setBusy(false); setReload((n) => n + 1);
    }
  };

  const steps = sel ? [...new Set(sel.cells.map((c) => c.step))].sort((a, b) => a - b) : [];
  const rows = sel ? [...new Set(sel.cells.map((c) => c.jobGradeCode))] : [];

  return (
    <>
      <Card i={1}>
        <CardHead
          title={tabs}
          right={
            <Actions primary={canWrite && <button type="button" className="btn btn--primary" disabled={busy || !ov} onClick={open}><LuPlus /> 새 버전</button>}>
              <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
            </Actions>
          }
        />
        <div className="section-stack">
          <p className="muted sm" role="note">임금 이력이 '급여표 따름'인 사원만 그 달 유효한 버전 금액으로 계산해요. 그 밖의 사원은 개인 임금 이력이 우선이에요.</p>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          {ov && ov.grades.length === 0 && <p className="badge badge--amber" role="status">공통코드 관리의 직급(JOB_GRADE)을 먼저 넣어 주세요.</p>}
          {!ov || ov.versions.length === 0 ? <p className="muted code-empty">{ov ? '급여표 버전이 없어요' : '불러오는 중이에요…'}</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="급여표 버전">
                <thead><tr><th>적용 기간</th><th>칸 수</th><th>메모</th><th /></tr></thead>
                <tbody>
                  {ov.versions.map((v) => (
                    <tr key={v.id}>
                      <td className="table__main">{v.effectiveFrom} ~ {v.effectiveTo ?? ''} {sel?.version.id === v.id && <Badge tone="blue">보는 중</Badge>}</td>
                      <td data-label="칸 수">{v.cellCount}칸</td>
                      <td data-label="메모">{v.note ?? ''}</td>
                      <td className="btn-row code-table__actions">
                        <button type="button" className="glass pill" onClick={() => void api.detail(v.id).then(setSel, (e) => toast(errText(e, '불러오지 못했어요')))}>보기</button>
                        {canDelete && v.id === latest?.id && (
                          <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(v.id)} aria-label="버전 삭제"><LuTrash2 /></button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {sel && (
            <div className="table-wrap">
              <table className="code-table" aria-label="직급·호봉 금액">
                <thead><tr><th>직급 \ 호봉</th>{steps.map((s) => <th key={s} className="num">{s}호봉</th>)}</tr></thead>
                <tbody>
                  {rows.map((g) => (
                    <tr key={g}>
                      <td className="table__main nowrap">{gradeName(g)}</td>
                      {steps.map((s) => <td key={s} className="num nowrap">{won(sel.cells.find((c) => c.jobGradeCode === g && c.step === s)?.amount)}</td>)}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </Card>

      <Modal open={form !== null} onClose={() => setForm(null)} title="새 급여표 버전">
        {form && ov && (
          <form className="form" onSubmit={(e) => void doPreview(e)} noValidate aria-label="급여표 버전 저장">
            <Field label="적용 시작일"><DateField value={form.effectiveFrom} onChange={(v) => patch({ effectiveFrom: v })} /></Field>
            <Field label="메모"><input className="input" maxLength={200} value={form.note} onChange={(e) => patch({ note: e.target.value })} /></Field>
            <Segmented small options={MODES} value={form.mode} onChange={(m) => patch({ mode: m })} label="만드는 방법" />
            {form.mode === '일괄 인상' ? (
              <>
                <Field label="기준 버전">
                  <select className="input" value={form.baseTableId ?? ''} onChange={(e) => patch({ baseTableId: Number(e.target.value) || null })}>
                    <option value="">기준 버전 고르기</option>
                    {ov.versions.map((v) => <option key={v.id} value={v.id}>{v.effectiveFrom} ~ {v.effectiveTo ?? ''}</option>)}
                  </select>
                </Field>
                <Segmented small options={RAISE_KIND} value={form.raiseKind} onChange={(k) => patch({ raiseKind: k })} label="인상 방식" />
                {form.raiseKind === '율(%)' ? (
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
                  <Field label="인상 금액(원)"><MoneyInput allowNegative value={form.value === '' ? null : Number(form.value)} onChange={(v) => patch({ value: v })} /></Field>
                )}
              </>
            ) : (
              <div className="section-stack">
                {form.cells.map((c, i) => (
                  <div key={i} className="btn-row" role="group" aria-label={`${i + 1}번째 칸`}>
                    <select className="input" aria-label="직급" value={c.jobGradeCode} onChange={(e) => setCell(i, { jobGradeCode: e.target.value })}>
                      <option value="">직급</option>
                      {ov.grades.map((g) => <option key={g.code} value={g.code}>{g.name}</option>)}
                    </select>
                    <input className="input num" aria-label="호봉" inputMode="numeric" value={String(c.step)} onChange={(e) => setCell(i, { step: Number(e.target.value) || 0 })} />
                    <MoneyInput aria-label="금액" value={c.amount} onChange={(v) => setCell(i, { amount: v === '' ? 0 : Number(v) })} />
                    <button type="button" className="glass pill" aria-label="칸 빼기" onClick={() => patch({ cells: form.cells.filter((_, j) => j !== i) })}><LuTrash2 /></button>
                  </div>
                ))}
                <Actions>
                  <button type="button" className="glass pill" onClick={() => patch({ cells: [...form.cells, { jobGradeCode: ov.grades[0]?.code ?? '', step: 1, amount: 0 }] })}><LuPlus /> 칸 더하기</button>
                </Actions>
              </div>
            )}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            {preview && <PreviewView p={preview} gradeName={gradeName} />}
            <div className="form__actions">
              <button type="submit" className="btn btn--ghost" disabled={busy}>미리보기</button>
              <button type="button" className="btn btn--primary" disabled={busy || !preview} onClick={() => void save()}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="급여표 버전 삭제">
        <div className="form">
          <p className="sm">가장 최근 버전을 삭제하고, 앞 버전이 이 버전 전날로 닫혀 있으면 다시 열어요.</p>
          <div className="form__actions">
            <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
          </div>
        </div>
      </Modal>
    </>
  );
}

function PreviewView({ p, gradeName }: { p: Preview; gradeName: (c: string) => string }) {
  return (
    <div className="section-stack" aria-label="변경 전후 비교">
      {(p.closePrevious || p.warnings.length > 0) && (
        <ul className="notice-list">
          {p.closePrevious && <li><Badge tone="blue">기간</Badge> {p.closePrevious.effectiveFrom} 버전을 {p.closePrevious.effectiveTo}까지로 닫아요</li>}
          {p.warnings.map((w) => <li key={w}><Badge tone="amber">확인</Badge> {w}</li>)}
        </ul>
      )}
      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="칸 변경 전후">
          <thead><tr><th>직급·호봉</th><th>변경 전</th><th>변경 후</th></tr></thead>
          <tbody>
            {p.cells.map((c) => (
              <tr key={`${c.jobGradeCode}#${c.step}`}>
                <td className="table__main nowrap">{gradeName(c.jobGradeCode)} {c.step}호봉</td>
                <td data-label="변경 전" className="num">{won(c.before)}</td><td data-label="변경 후" className="num">{won(c.after)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {p.employees.length === 0 ? <p className="muted sm">급여표를 따르는 사원이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="대상 사원 변경 전후">
            <thead><tr><th>사원</th><th>직급·호봉</th><th>기준일</th><th>변경 전</th><th>변경 후</th></tr></thead>
            <tbody>
              {p.employees.map((e) => (
                <tr key={`${e.empId}-${e.from}`}>
                  <td className="table__main nowrap">{e.empName} <span className="muted sm">{e.empNo}</span></td>
                  <td data-label="직급·호봉">{gradeName(e.jobGradeCode)} {e.step}호봉</td><td data-label="기준일">{e.from}</td>
                  <td data-label="변경 전" className="num">{won(e.before)}</td><td data-label="변경 후" className="num">{won(e.after)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="field"><span className="field__label">{label}</span>{children}</label>;
}
