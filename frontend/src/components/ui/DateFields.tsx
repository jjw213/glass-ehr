import { useEffect, useRef, useState, type CSSProperties, type KeyboardEvent, type ReactNode, type Ref } from 'react';
import { createPortal } from 'react-dom';
import { DayPicker, type Matcher } from 'react-day-picker';
import { ko } from 'react-day-picker/locale';
import { LuCalendar, LuChevronLeft, LuChevronRight, LuClock } from 'react-icons/lu';
import { seoulToday } from '../../lib/orgTree';

/*
 * 날짜·시간·월 선택 부품(#259). 값은 브라우저 기본 입력과 같은 문자열이다.
 *   DateField  'YYYY-MM-DD'   TimeField 'HH:mm'   MonthField 'YYYY-MM'   빈 값은 ''
 * 글자로 직접 입력할 수도 있고(형식·범위가 맞을 때만 onChange), 버튼으로 유리 카드 팝오버를 연다.
 * 휴대폰 폭(599px 이하)에서는 아래에서 올라오는 시트로 연다.
 * 달력은 react-day-picker v9 를 스타일 없이 쓰고 모양은 global.css 의 .rdp-* 규칙으로 입힌다.
 * 달력 머리의 연도·월은 목록에서 바로 고를 수 있다(생년월일처럼 먼 날짜도 몇 번에 고른다).
 */

export type PickerFieldProps = {
  value: string;
  onChange: (value: string) => void;
  min?: string;
  max?: string;
  disabled?: boolean;
  required?: boolean;
  id?: string;
  name?: string;
  className?: string;
  placeholder?: string;
  'aria-label'?: string;
};

const pad = (n: number) => String(n).padStart(2, '0');
const cls = (...c: Array<string | false | null | undefined>) => c.filter(Boolean).join(' ');
const inRange = (v: string, min?: string, max?: string) => (!min || v >= min) && (!max || v <= max);

/** 'YYYY-MM-DD' 또는 'YYYYMMDD' → 'YYYY-MM-DD'. 없는 날짜(2월 30일 등)는 null */
export function normalizeDate(text: string): string | null {
  const m = /^(\d{4})-?(\d{2})-?(\d{2})$/.exec(text.trim());
  if (!m) return null;
  const y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
  const dt = new Date(y, mo - 1, d);
  if (y < 1000 || dt.getFullYear() !== y || dt.getMonth() !== mo - 1 || dt.getDate() !== d) return null;
  return `${m[1]}-${m[2]}-${m[3]}`;
}

/** 'H:mm'·'HH:mm'·'HHmm' → 'HH:mm' */
export function normalizeTime(text: string): string | null {
  const m = /^(\d{1,2}):?(\d{2})$/.exec(text.trim());
  if (!m) return null;
  const h = Number(m[1]), mi = Number(m[2]);
  return h < 24 && mi < 60 ? `${pad(h)}:${pad(mi)}` : null;
}

/** 'YYYY-MM'·'YYYYMM' → 'YYYY-MM' */
export function normalizeMonth(text: string): string | null {
  const m = /^(\d{4})-?(\d{2})$/.exec(text.trim());
  if (!m) return null;
  const mo = Number(m[2]);
  return Number(m[1]) >= 1000 && mo >= 1 && mo <= 12 ? `${m[1]}-${m[2]}` : null;
}

const toDate = (v?: string) => {
  const n = v ? normalizeDate(v) : null;
  if (!n) return undefined;
  return new Date(Number(n.slice(0, 4)), Number(n.slice(5, 7)) - 1, Number(n.slice(8, 10)));
};
const ymdOf = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;

type Kind = 'date' | 'time' | 'month';
const SPEC: Record<Kind, { placeholder: string; button: string; title: string; w: number; h: number; icon: ReactNode }> = {
  date: { placeholder: 'YYYY-MM-DD', button: '달력 열기', title: '날짜 선택', w: 316, h: 392, icon: <LuCalendar /> },
  time: { placeholder: 'HH:mm', button: '시간 목록 열기', title: '시간 선택', w: 232, h: 300, icon: <LuClock /> },
  month: { placeholder: 'YYYY-MM', button: '월 목록 열기', title: '월 선택', w: 288, h: 252, icon: <LuCalendar /> },
};

type PanelApi = { commit: (value: string, close: boolean) => void };

function PickerField({ kind, accept, panel, ...p }: PickerFieldProps & {
  kind: Kind;
  accept: (text: string) => string | null;
  panel: (api: PanelApi) => ReactNode;
}) {
  const spec = SPEC[kind];
  const wrapRef = useRef<HTMLSpanElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const btnRef = useRef<HTMLButtonElement>(null);
  const panelRef = useRef<HTMLDivElement>(null);
  // 입력 중인 글자(형식이 다 맞기 전). null 이면 value 를 그대로 보여 준다.
  const [draft, setDraft] = useState<string | null>(null);
  const [open, setOpen] = useState<null | { sheet: boolean; style?: CSSProperties; host: Element }>(null);

  const close = (focusBack: boolean) => {
    setOpen(null);
    if (focusBack) btnRef.current?.focus();
  };

  useEffect(() => {
    if (!open) return;
    const onScroll = (e: Event) => {
      if (panelRef.current && e.target instanceof Node && panelRef.current.contains(e.target)) return;
      setOpen(null);
    };
    const onResize = () => setOpen(null);
    window.addEventListener('scroll', onScroll, true);
    window.addEventListener('resize', onResize);
    return () => {
      window.removeEventListener('scroll', onScroll, true);
      window.removeEventListener('resize', onResize);
    };
  }, [open]);

  const openPanel = () => {
    const wrap = wrapRef.current;
    if (!wrap || p.disabled) return;
    const host = wrap.closest('.theme') ?? document.body;
    const sheet = typeof window.matchMedia === 'function' && window.matchMedia('(max-width: 599px)').matches;
    if (sheet) { setOpen({ sheet, host }); return; }
    const r = wrap.getBoundingClientRect();
    const vw = window.innerWidth, vh = window.innerHeight;
    const left = Math.max(8, Math.min(r.left, vw - spec.w - 8));
    const below = r.bottom + 6;
    const top = below + spec.h <= vh - 8 || r.top - spec.h - 6 < 8 ? below : r.top - spec.h - 6;
    setOpen({ sheet, host, style: { left, top, width: spec.w } });
  };

  const commit = (value: string, shouldClose: boolean) => {
    setDraft(null);
    if (value !== p.value) p.onChange(value);
    if (shouldClose) close(true);
  };

  const text = draft ?? p.value;
  const invalid = draft !== null && draft.trim() !== '' && accept(draft) === null;

  useEffect(() => {
    inputRef.current?.setCustomValidity(invalid ? `${spec.title} 형식 또는 범위를 확인해 주세요.` : '');
  }, [invalid, spec.title]);

  const onPanelKey = (e: KeyboardEvent) => {
    if (e.key === 'Escape') { e.stopPropagation(); e.preventDefault(); close(true); }
  };

  return (
    <span className={cls('picker', p.className)} ref={wrapRef}>
      <input
        ref={inputRef}
        className="input picker__input"
        id={p.id}
        name={p.name}
        type="text"
        inputMode="numeric"
        autoComplete="off"
        placeholder={p.placeholder ?? spec.placeholder}
        aria-label={p['aria-label']}
        aria-invalid={invalid || undefined}
        required={p.required}
        disabled={p.disabled}
        value={text}
        onChange={(e) => {
          const t = e.target.value;
          if (t.trim() === '') { setDraft(t === '' ? null : t); if (p.value !== '') p.onChange(''); return; }
          const v = accept(t);
          if (v === null) { setDraft(t); return; }
          setDraft(null);
          if (v !== p.value) p.onChange(v);
        }}
        onKeyDown={(e) => { if (e.key === 'ArrowDown' && e.altKey) { e.preventDefault(); openPanel(); } }}
      />
      <button
        ref={btnRef}
        type="button"
        className="picker__btn"
        aria-label={spec.button}
        aria-haspopup="dialog"
        aria-expanded={open !== null}
        disabled={p.disabled}
        onClick={() => (open ? close(false) : openPanel())}
      >
        {spec.icon}
      </button>
      {open && createPortal(
        <>
          <div className={cls('picker-backdrop', open.sheet && 'picker-backdrop--dim')} onClick={() => close(false)} />
          <div
            ref={panelRef}
            className={cls('glass picker-pop', `picker-pop--${kind}`, open.sheet && 'picker-pop--sheet')}
            style={open.style}
            role="dialog"
            aria-label={spec.title}
            onKeyDown={onPanelKey}
          >
            {open.sheet && <div className="picker-pop__grab" />}
            {panel({ commit })}
          </div>
        </>,
        open.host,
      )}
    </span>
  );
}

/* ---------- 날짜 ---------- */
export function DateField(props: PickerFieldProps) {
  const accept = (t: string) => {
    const v = normalizeDate(t);
    return v && inRange(v, props.min, props.max) ? v : null;
  };
  return <PickerField {...props} kind="date" accept={accept} panel={(api) => <DatePanel {...props} {...api} />} />;
}

function DatePanel({ value, min, max, required, commit }: PickerFieldProps & PanelApi) {
  const selected = toDate(value);
  const minDate = toDate(min), maxDate = toDate(max);
  const today = seoulToday();
  const todayDate = toDate(today)!;
  const [month, setMonth] = useState<Date>(() => {
    if (selected) return selected;
    if (minDate && today < ymdOf(minDate)) return minDate;
    if (maxDate && today > ymdOf(maxDate)) return maxDate;
    return todayDate;
  });
  // 연·월 바로 고르기(생년월일처럼 먼 날짜): 범위가 없으면 100년 전 ~ 10년 뒤
  const startMonth = minDate ?? new Date(todayDate.getFullYear() - 100, 0, 1);
  const endMonth = maxDate ?? new Date(todayDate.getFullYear() + 10, 11, 1);
  const disabled: Matcher[] = [];
  if (minDate) disabled.push({ before: minDate });
  if (maxDate) disabled.push({ after: maxDate });
  return (
    <>
      <DayPicker
        mode="single"
        required
        locale={ko}
        today={todayDate}
        selected={selected}
        onSelect={(d: Date) => commit(ymdOf(d), true)}
        month={month}
        onMonthChange={setMonth}
        captionLayout="dropdown"
        startMonth={startMonth}
        endMonth={endMonth}
        disabled={disabled}
        autoFocus
        modifiers={{ weekend: { dayOfWeek: [0, 6] } }}
        modifiersClassNames={{ weekend: 'rdp-weekend' }}
      />
      <div className="picker-pop__foot btn-row">
        <button type="button" className="btn btn--ghost" disabled={!inRange(today, min, max)} onClick={() => commit(today, true)}>오늘</button>
        {!required && <button type="button" className="btn btn--ghost" onClick={() => commit('', true)}>지우기</button>}
      </div>
    </>
  );
}

/* ---------- 시간 ---------- */
type Opt = { value: string; label: string; disabled: boolean };

/** 위·아래 화살표로 옮기고 Enter·Space 로 고르는 목록(listbox) */
function OptionList({ label, options, selected, onPick, autoFocus, listRef }: {
  label: string; options: Opt[]; selected: string; onPick: (v: string) => void; autoFocus?: boolean; listRef?: Ref<HTMLUListElement>;
}) {
  const own = useRef<HTMLUListElement>(null);
  const focusable = options.find((o) => o.value === selected && !o.disabled)?.value ?? options.find((o) => !o.disabled)?.value;
  useEffect(() => {
    const el = own.current?.querySelector<HTMLElement>(`[data-v="${focusable ?? ''}"]`);
    el?.scrollIntoView?.({ block: 'center' });
    if (autoFocus) el?.focus();
    // 처음 열 때만 맞춘다
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  const setRefs = (el: HTMLUListElement | null) => {
    own.current = el;
    if (typeof listRef === 'function') listRef(el);
    else if (listRef) (listRef as { current: HTMLUListElement | null }).current = el;
  };
  const onKey = (e: KeyboardEvent<HTMLUListElement>) => {
    const items = [...e.currentTarget.querySelectorAll<HTMLElement>('[role="option"]:not([aria-disabled="true"])')];
    const i = items.indexOf(document.activeElement as HTMLElement);
    let next: HTMLElement | undefined;
    if (e.key === 'ArrowDown') next = items[Math.min(items.length - 1, i + 1)];
    else if (e.key === 'ArrowUp') next = items[Math.max(0, i - 1)];
    else if (e.key === 'Home') next = items[0];
    else if (e.key === 'End') next = items[items.length - 1];
    else if ((e.key === 'Enter' || e.key === ' ') && i >= 0) { e.preventDefault(); onPick(items[i].dataset.v ?? ''); return; }
    else return;
    e.preventDefault();
    next?.focus();
    next?.scrollIntoView?.({ block: 'nearest' });
  };
  return (
    <ul className="time-pick__list" role="listbox" aria-label={label} ref={setRefs} onKeyDown={onKey}>
      {options.map((o) => (
        <li
          key={o.value}
          role="option"
          data-v={o.value}
          aria-selected={o.value === selected}
          aria-disabled={o.disabled || undefined}
          tabIndex={o.value === focusable ? 0 : -1}
          className={cls('time-pick__opt', o.value === selected && 'on')}
          onClick={() => !o.disabled && onPick(o.value)}
        >
          {o.label}
        </li>
      ))}
    </ul>
  );
}

/** step: 분 단위 간격(기본 1분). 직접 입력도 step 에 맞는 분만 받는다. */
export function TimeField({ step = 1, ...props }: PickerFieldProps & { step?: number }) {
  const s = Math.max(1, Math.min(60, Math.floor(step)));
  const accept = (t: string) => {
    const v = normalizeTime(t);
    return v && Number(v.slice(3)) % s === 0 && inRange(v, props.min, props.max) ? v : null;
  };
  return <PickerField {...props} kind="time" accept={accept} panel={(api) => <TimePanel {...props} {...api} step={s} />} />;
}

function TimePanel({ value, min, max, step, commit }: PickerFieldProps & PanelApi & { step: number }) {
  const minuteRef = useRef<HTMLUListElement>(null);
  const [hour, minute] = value ? [value.slice(0, 2), value.slice(3, 5)] : ['', ''];
  const minutes: string[] = [];
  for (let m = 0; m < 60; m += step) minutes.push(pad(m));
  const ok = (h: string, m: string) => inRange(`${h}:${m}`, min, max);
  const hours = Array.from({ length: 24 }, (_, h) => pad(h));
  const pickHour = (h: string) => {
    const m = minutes.find((x) => x === minute && ok(h, x)) ?? minutes.find((x) => ok(h, x));
    if (m === undefined) return;
    commit(`${h}:${m}`, false);
    // 시를 고르면 분 목록으로 넘어간다
    setTimeout(() => minuteRef.current?.querySelector<HTMLElement>('[tabindex="0"]')?.focus(), 0);
  };
  return (
    <div className="time-pick">
      <OptionList
        label="시"
        autoFocus
        selected={hour}
        onPick={pickHour}
        options={hours.map((h) => ({ value: h, label: `${h}시`, disabled: !minutes.some((m) => ok(h, m)) }))}
      />
      <OptionList
        key={hour}
        label="분"
        listRef={minuteRef}
        selected={minute}
        onPick={(m) => hour && commit(`${hour}:${m}`, true)}
        options={minutes.map((m) => ({ value: m, label: `${m}분`, disabled: !hour || !ok(hour, m) }))}
      />
    </div>
  );
}

/* ---------- 월 ---------- */
export function MonthField(props: PickerFieldProps) {
  const accept = (t: string) => {
    const v = normalizeMonth(t);
    return v && inRange(v, props.min, props.max) ? v : null;
  };
  return <PickerField {...props} kind="month" accept={accept} panel={(api) => <MonthPanel {...props} {...api} />} />;
}

function MonthPanel({ value, min, max, commit }: PickerFieldProps & PanelApi) {
  const thisMonth = seoulToday().slice(0, 7);
  const start = value || (min && thisMonth < min ? min : max && thisMonth > max ? max : thisMonth);
  const [cur, setCur] = useState({ y: Number(start.slice(0, 4)), m: Number(start.slice(5, 7)) });
  const [kbd, setKbd] = useState(true); // 처음 열 때와 키보드로 옮길 때만 초점을 옮긴다
  const gridRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (kbd) gridRef.current?.querySelector<HTMLElement>(`[data-m="${cur.m}"]`)?.focus();
  }, [cur, kbd]);
  const move = (delta: number) => {
    let y = cur.y, m = cur.m + delta;
    while (m < 1) { m += 12; y -= 1; }
    while (m > 12) { m -= 12; y += 1; }
    setKbd(true);
    setCur({ y, m });
  };
  const onKey = (e: KeyboardEvent) => {
    const d = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -3, ArrowDown: 3, PageUp: -12, PageDown: 12 }[e.key];
    if (d === undefined) return;
    e.preventDefault();
    move(d);
  };
  const year = (delta: number) => { setKbd(false); setCur({ y: cur.y + delta, m: cur.m }); };
  return (
    <div className="month-pick">
      <div className="month-pick__head">
        <button type="button" className="picker__nav" aria-label="이전 해" onClick={() => year(-1)}><LuChevronLeft /></button>
        <strong aria-live="polite">{cur.y}년</strong>
        <button type="button" className="picker__nav" aria-label="다음 해" onClick={() => year(1)}><LuChevronRight /></button>
      </div>
      <div className="month-pick__grid" role="group" aria-label={`${cur.y}년`} ref={gridRef} onKeyDown={onKey}>
        {Array.from({ length: 12 }, (_, i) => i + 1).map((m) => {
          const key = `${cur.y}-${pad(m)}`;
          return (
            <button
              key={m}
              type="button"
              data-m={m}
              tabIndex={m === cur.m ? 0 : -1}
              aria-pressed={key === value}
              aria-current={key === thisMonth ? 'date' : undefined}
              disabled={!inRange(key, min, max)}
              className={cls('month-pick__m', key === value && 'on', key === thisMonth && 'today')}
              onClick={() => commit(key, true)}
            >
              {m}월
            </button>
          );
        })}
      </div>
    </div>
  );
}
