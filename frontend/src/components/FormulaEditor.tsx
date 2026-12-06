import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import type { FormulaApi, FormulaEvaluation, FormulaUnit, FormulaVariableInfo } from '../api/formulas';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/** 설계 2.1 의 함수. 자동완성에서 고르면 `이름(` 까지 넣는다. */
const FUNCTIONS: readonly { name: string; hint: string }[] = [
  { name: 'if', hint: 'if(조건, 참일 때, 거짓일 때)' },
  { name: 'min', hint: 'min(식, 식, ...)' },
  { name: 'max', hint: 'max(식, 식, ...)' },
  { name: 'round', hint: 'round(식, 자리) 반올림 — 0 원, -1 10원' },
  { name: 'floor', hint: 'floor(식, 자리) 내림' },
  { name: 'ceil', hint: 'ceil(식, 자리) 올림' },
];

const UNIT_LABEL: Record<FormulaUnit, string> = { WON: '원', MINUTE: '분', DAY: '일', MONTH: '개월', YEAR: '년', ITEM: '' };
const NUMBER = /^-?\d+(\.\d+)?$/;

interface Suggestion { name: string; insert: string; hint: string }
type Check =
  | { state: 'idle' }
  | { state: 'checking' }
  | { state: 'ok'; variables: FormulaVariableInfo[] }
  | { state: 'error'; message: string };

/** 커서 앞의 이름 조각(영문·숫자·_)과 시작 위치. */
function wordBefore(text: string, caret: number): { word: string; start: number } {
  const m = /[A-Za-z_][A-Za-z0-9_]*$/.exec(text.slice(0, caret));
  return m ? { word: m[0], start: caret - m[0].length } : { word: '', start: caret };
}

function formatValue(value: string, unit: FormulaUnit): string {
  const n = /^-?\d+$/.test(value) ? BigInt(value).toLocaleString('ko-KR') : value;
  return UNIT_LABEL[unit] ? `${n}${UNIT_LABEL[unit]}` : n;
}

/**
 * 계산식 편집기 공통 부품 (#215, 설계 docs/common-parts-design.md 2장).
 * - 식 입력: 변수(서버 등록부 `FormulaVariable` + 쓰는 쪽이 넘긴 INPUT_·ITEM_ 변수)와 함수 자동완성(↑↓ 고르기, Enter·Tab 넣기, Esc 닫기).
 * - 즉시 검증: 입력을 멈추면 서버 저장 검증을 불러 오류(줄·칸 포함)를 보여 준다. 원 단위 식은 반올림 함수가 없으면 오류(설계 2.3).
 * - 미리 계산: 식이 쓰는 변수마다 예시 사원 값을 넣고 서버 시험 계산(설계 2.4)으로 결과와 단계별 값을 본다.
 * 식은 화면에서 실행하지 않는다(설계 2.5). 금액은 서버가 문자열로 준 값을 그대로 보여 준다.
 */
export function FormulaEditor({ api, value, onChange, unit = 'WON', extraVariables = [], label = '계산식', debounceMs = 400 }: {
  api: FormulaApi; value: string; onChange: (v: string) => void; unit?: FormulaUnit;
  /** 등록부에 없는 동적 변수(INPUT_<항목코드>·ITEM_<항목코드>) 중 이 화면에서 쓸 수 있는 것. */
  extraVariables?: FormulaVariableInfo[];
  label?: string; debounceMs?: number;
}) {
  const ref = useRef<HTMLTextAreaElement>(null);
  const [known, setKnown] = useState<FormulaVariableInfo[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [caret, setCaret] = useState<number | null>(null);
  const [active, setActive] = useState(0);
  const [closed, setClosed] = useState(false);
  const [check, setCheck] = useState<Check>({ state: 'idle' });
  const [sample, setSample] = useState<Record<string, string>>({});
  const [result, setResult] = useState<FormulaEvaluation | null>(null);
  const [runError, setRunError] = useState<string | null>(null);
  const [running, setRunning] = useState(false);
  const pendingCaret = useRef<number | null>(null);
  const runSequence = useRef(0);

  useEffect(() => {
    let alive = true;
    api.variables().then((v) => { if (alive) setKnown(v.variables); })
      .catch((e: unknown) => { if (alive) setLoadError(errText(e, '변수 목록을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api]);

  // 즉시 검증: 마지막 입력 뒤 debounceMs 지나면 한 번. 늦게 온 이전 응답은 버린다.
  useEffect(() => {
    runSequence.current += 1;
    setRunning(false);
    setResult(null);
    setRunError(null);
    if (!value.trim()) { setCheck({ state: 'idle' }); return; }
    let alive = true;
    setCheck({ state: 'checking' });
    const t = setTimeout(() => {
      api.test({ formula: value, unit })
        .then((r) => { if (alive) setCheck({ state: 'ok', variables: r.variables }); })
        .catch((e: unknown) => { if (alive) setCheck({ state: 'error', message: errText(e, '검증하지 못했어요') }); });
    }, debounceMs);
    return () => { alive = false; clearTimeout(t); };
  }, [api, value, unit, debounceMs]);

  // 자동완성으로 넣은 뒤 커서를 넣은 글자 끝으로 옮긴다.
  useEffect(() => {
    const at = pendingCaret.current;
    if (at === null || !ref.current) return;
    pendingCaret.current = null;
    ref.current.focus();
    ref.current.setSelectionRange(at, at);
  }, [value]);

  const all = useMemo(() => {
    const seen = new Set(known.map((v) => v.name));
    return [...known, ...extraVariables.filter((v) => !seen.has(v.name))];
  }, [known, extraVariables]);

  const { word, start } = caret === null ? { word: '', start: 0 } : wordBefore(value, caret);
  const suggestions: Suggestion[] = useMemo(() => {
    if (!word || closed) return [];
    const w = word.toUpperCase();
    const vars = all.filter((v) => v.name.startsWith(w) && v.name !== word)
      .map((v) => ({ name: v.name, insert: v.name, hint: v.unitLabel }));
    const fns = FUNCTIONS.filter((f) => f.name.toUpperCase().startsWith(w) && f.name !== word)
      .map((f) => ({ name: f.name, insert: `${f.name}(`, hint: f.hint }));
    return [...fns, ...vars].slice(0, 12);
  }, [all, word, closed]);
  const open = suggestions.length > 0;

  const accept = (s: Suggestion) => {
    if (caret === null) return;
    const next = value.slice(0, start) + s.insert + value.slice(caret);
    const at = start + s.insert.length;
    pendingCaret.current = at;
    setCaret(at);
    setActive(0);
    onChange(next);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (!open) return;
    if (e.key === 'ArrowDown') { e.preventDefault(); setActive((i) => (i + 1) % suggestions.length); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); setActive((i) => (i - 1 + suggestions.length) % suggestions.length); }
    else if (e.key === 'Enter' || e.key === 'Tab') { e.preventDefault(); accept(suggestions[Math.min(active, suggestions.length - 1)]); }
    else if (e.key === 'Escape') { e.preventDefault(); setClosed(true); }
  };

  const used = check.state === 'ok' ? check.variables : [];
  const missing = used.filter((v) => !NUMBER.test((sample[v.name] ?? '').trim()));
  const run = async () => {
    const sequence = ++runSequence.current;
    setRunning(true);
    setRunError(null);
    setResult(null);
    try {
      const s: Record<string, string> = {};
      for (const v of used) s[v.name] = sample[v.name].trim();
      const r = await api.test({ formula: value, unit, sample: s });
      if (sequence === runSequence.current) setResult(r.result);
    } catch (e) {
      if (sequence === runSequence.current) setRunError(errText(e, '미리 계산하지 못했어요'));
    } finally {
      if (sequence === runSequence.current) setRunning(false);
    }
  };

  return (
    <div className="formula-editor">
      <label className="field">
        <span className="field__label">{label}{UNIT_LABEL[unit] && ` (결과: ${UNIT_LABEL[unit]})`}</span>
        <textarea
          ref={ref} className="input formula-editor__input" rows={3} value={value} spellCheck={false}
          aria-autocomplete="list" aria-expanded={open}
          onChange={(e) => { setCaret(e.target.selectionStart); setClosed(false); setActive(0); onChange(e.target.value); }}
          onSelect={(e) => setCaret(e.currentTarget.selectionStart)}
          onKeyDown={onKeyDown}
          onBlur={() => setClosed(true)}
          onFocus={() => setClosed(false)}
        />
      </label>
      {open && (
        <ul className="formula-editor__suggest glass" role="listbox">
          {suggestions.map((s, i) => (
            <li key={s.name} role="option" aria-selected={i === active}
              className={i === active ? 'is-active' : undefined}
              onMouseDown={(e) => { e.preventDefault(); accept(s); }}>
              <code>{s.name}</code> <span className="muted">{s.hint}</span>
            </li>
          ))}
        </ul>
      )}
      {loadError && <p className="formula-editor__error" role="alert">{loadError}</p>}
      <p className="formula-editor__status" aria-live="polite">
        {check.state === 'checking' && <span className="muted">검사 중…</span>}
        {check.state === 'ok' && <span className="badge badge--green">식이 올바라요</span>}
        {check.state === 'error' && <span className="formula-editor__error" role="alert">{check.message}</span>}
      </p>

      {check.state === 'ok' && (
        <section className="formula-editor__preview">
          <h4>예시 사원으로 미리 계산</h4>
          {used.length === 0 && <p className="muted">변수가 없는 식이에요.</p>}
          {used.map((v) => {
            const raw = sample[v.name] ?? '';
            const bad = raw.trim() !== '' && !NUMBER.test(raw.trim());
            return (
              <label key={v.name} className="field">
                <span className="field__label"><code>{v.name}</code>{v.unitLabel && ` (${v.unitLabel})`}</span>
                <input className="input" inputMode="decimal" value={raw} aria-label={v.name}
                  onChange={(e) => {
                    runSequence.current += 1;
                    setRunning(false);
                    setResult(null);
                    setRunError(null);
                    setSample((p) => ({ ...p, [v.name]: e.target.value }));
                  }} />
                {bad && <span className="formula-editor__error">숫자로 적어 주세요</span>}
              </label>
            );
          })}
          <div className="form__actions">
            <button type="button" className="glass pill" disabled={running || missing.length > 0} onClick={() => void run()}>
              미리 계산
            </button>
          </div>
          {runError && <p className="formula-editor__error" role="alert">{runError}</p>}
          {result && (
            <div className="formula-editor__result">
              <p>결과 <strong>{formatValue(result.value, unit)}</strong></p>
              <ol className="formula-editor__steps">
                {result.steps.map((s, i) => <li key={i}><code>{s.expression}</code> = {s.value}</li>)}
              </ol>
            </div>
          )}
        </section>
      )}
    </div>
  );
}
