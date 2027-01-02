import { useEffect, useRef, useState, type CSSProperties, type PointerEvent as ReactPointerEvent, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { useStore } from '../../state/store';
import { avatarText } from '../../lib/avatarText';

import { Actions } from './Actions';

export { DateField, TimeField, MonthField } from './DateFields';
export { MoneyInput, withCommas, moneyDigits } from './MoneyInput';
export { Actions };

/** CSS custom properties helper: vars({ i: 2 }) → { '--i': 2 } */
export const vars = (o: Record<string, string | number>) =>
  Object.fromEntries(Object.entries(o).map(([k, v]) => ['--' + k, v])) as CSSProperties;

export const cx = (...c: Array<string | false | null | undefined>) => c.filter(Boolean).join(' ');

/* ---------- Glass card (rises in with a stagger index) ---------- */
export function Card({ i = 0, className, children, onClick }: { i?: number; className?: string; children: ReactNode; onClick?: () => void }) {
  return (
    <section className={cx('glass card rise', onClick && 'card--click', className)} style={vars({ i })} onClick={onClick}>
      {children}
    </section>
  );
}

export function CardHead({ title, sub, right }: { title: ReactNode; sub?: ReactNode; right?: ReactNode }) {
  return (
    <div className="card-head">
      <div>
        <h3>{title}</h3>
        {sub && <p className="muted sm">{sub}</p>}
      </div>
      {right}
    </div>
  );
}

export function PageHead({ title, sub, right }: { title: ReactNode; sub?: ReactNode; right?: ReactNode }) {
  return (
    <header className="page-head rise" style={vars({ i: 0 })}>
      <div>
        <h1>{title}</h1>
        {sub && <p className="muted">{sub}</p>}
      </div>
      {right && <Actions className="page-head__right">{right}</Actions>}
    </header>
  );
}

/* ---------- Avatar ---------- */
export function Avatar({ name, dept, size = 36, ring }: { name: string; dept?: string; size?: number; ring?: boolean }) {
  const store = useStore();
  const color = (dept && store.dept(dept)?.color) || '#ff7a2f';
  const text = avatarText(name);
  // 글자 수에 맞춰 크기 조정: 1글자는 크게, 2글자는 원 안에 한 줄로 들어가게
  const fontSize = Math.round(size * (Array.from(text).length <= 1 ? 0.42 : 0.34));
  return (
    <span
      className={cx('avatar', ring && 'avatar--ring')}
      style={{ width: size, height: size, fontSize, background: `linear-gradient(140deg, ${color}, ${color}99)` }}
      aria-hidden
    >
      {text}
    </span>
  );
}

/* ---------- small bits ---------- */
export function Badge({ children, tone = 'neutral' }: { children: ReactNode; tone?: 'neutral' | 'green' | 'red' | 'amber' | 'blue' }) {
  return <span className={`badge badge--${tone}`}>{children}</span>;
}

export function Toggle({ checked, onChange, label, disabled, id }: {
  checked: boolean; onChange: (v: boolean) => void; label: string; disabled?: boolean; id?: string;
}) {
  return (
    <button type="button" role="switch" id={id} aria-checked={checked} aria-label={label} disabled={disabled}
      className={cx('toggle', checked && 'on')} onClick={() => onChange(!checked)}>
      <span />
    </button>
  );
}

/**
 * 켜고 끄는 설정 한 줄(토글 + 글자). 하나만 켜고 끄는 값은 체크박스 대신 이것을 쓴다.
 * 여러 개를 함께 고르는 목록(고용형태·권한 등)과 동의·확인 표시는 체크박스를 그대로 쓴다.
 * 글자를 눌러도 토글이 바뀐다(label 이 안의 버튼으로 클릭을 넘긴다).
 */
export function ToggleLine({ checked, onChange, label, disabled, children, className }: {
  checked: boolean; onChange: (v: boolean) => void; label: string; disabled?: boolean; children?: ReactNode; className?: string;
}) {
  return (
    <label className={cx('toggle-line', className)}>
      <Toggle checked={checked} onChange={onChange} label={label} disabled={disabled} />
      <span>{children ?? label}</span>
    </label>
  );
}

export function Segmented<T extends string>({ options, value, onChange, small, scroll, label }: {
  options: readonly T[]; value: T; onChange: (v: T) => void; small?: boolean;
  /** 탭이 많을 때 칸을 줄이지 않고 가로 스크롤한다. */
  scroll?: boolean;
  label?: string;
}) {
  const ref = useRef<HTMLDivElement>(null);
  // 좁은 화면에서 탭이 가로로 넘칠 때 고른 탭이 가려지지 않게 그 탭까지 가로로만 옮긴다(세로 화면은 움직이지 않음).
  useEffect(() => {
    const box = ref.current;
    const on = box?.querySelector<HTMLElement>('[aria-selected="true"]');
    if (!box || !on || box.scrollWidth <= box.clientWidth) return;
    const left = on.getBoundingClientRect().left - box.getBoundingClientRect().left + box.scrollLeft;
    if (left < box.scrollLeft || left + on.offsetWidth > box.scrollLeft + box.clientWidth) {
      box.scrollLeft = Math.max(0, left - (box.clientWidth - on.offsetWidth) / 2);
    }
  }, [value]);
  return (
    <div ref={ref} className={cx('seg', small && 'seg--sm', scroll && 'seg--scroll')} style={vars({ n: options.length })} role="tablist" aria-label={label}>
      <div className="seg__options">
        {options.map((o) => (
          <button key={o} type="button" role="tab" aria-selected={o === value} className={cx(o === value && 'on')} onClick={() => onChange(o)}>
            {o}
          </button>
        ))}
      </div>
    </div>
  );
}

export function Sparkline({ data, color = '#fff', height = 34 }: { data: number[]; color?: string; height?: number }) {
  const w = 100, h = 30;
  const min = Math.min(...data), max = Math.max(...data);
  const pts = data.map((v, i) => [(i / (data.length - 1)) * w, h - ((v - min) / (max - min || 1)) * (h - 4) - 2]);
  const d = pts.map((p, i) => (i ? 'L' : 'M') + p[0].toFixed(1) + ' ' + p[1].toFixed(1)).join(' ');
  return (
    <svg className="spark" viewBox={`0 0 ${w} ${h}`} preserveAspectRatio="none" style={{ height }} aria-hidden>
      <path d={`${d} L${w} ${h} L0 ${h}Z`} fill={color} opacity=".12" />
      <path d={d} fill="none" stroke={color} strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" vectorEffect="non-scaling-stroke" className="spark__line" />
    </svg>
  );
}

/* ---------- Modal / sheet ---------- */
/** 아래로 끌어 닫는 기준: 이만큼 내리거나(px) 빠르게 내리면(px/ms, 짧게 튕기기) 닫는다. */
const SHEET_CLOSE_PX = 100;
const SHEET_FLICK_SPEED = 0.6;
const SHEET_FLICK_MIN_PX = 24;

/**
 * locked: 처리 중(저장·업로드 등)이라 닫으면 안 될 때 true. Esc·바깥 누르기·끌어 닫기를 모두 막는다.
 * 콜백만 빈 함수로 바꾸면 끌어 닫기 애니메이션이 먼저 돌아 창이 화면 밖으로 사라진 채 남기 때문이다.
 */
export function Modal({ open, onClose, title, children, locked = false }: { open: boolean; onClose: () => void; title: string; children: ReactNode; locked?: boolean }) {
  const panelRef = useRef<HTMLDivElement>(null);
  const grabRef = useRef<HTMLDivElement>(null);
  const drag = useRef<{ id: number; y: number; t: number; dy: number } | null>(null);
  const closeTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lockedRef = useRef(locked);
  lockedRef.current = locked;
  const close = () => { if (!lockedRef.current) onClose(); };

  useEffect(() => {
    if (!open || locked) return;
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose, locked]);
  useEffect(() => () => { if (closeTimer.current) clearTimeout(closeTimer.current); }, []);

  /*
   * 휴대폰 아래 시트: 위쪽 손잡이·제목 줄을 아래로 끌면 시트가 따라 내려오고, 충분히 내리거나 빠르게 튕기면 닫힌다.
   * 덜 내리면 제자리로 돌아간다. 손잡이는 좁은 화면에서만 보이므로(CSS) 데스크탑 창에는 영향이 없다.
   */
  const setPanel = (transform: string, transition: string) => {
    const el = panelRef.current;
    if (!el) return;
    el.style.transition = transition;
    el.style.transform = transform;
  };
  const onDragStart = (e: ReactPointerEvent<HTMLElement>) => {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (closeTimer.current || lockedRef.current) return;
    // 넓은 화면(가운데 창)에서는 손잡이가 숨겨져 있고, 그때는 제목을 끌어도 아무 일도 하지 않는다.
    if (!grabRef.current || getComputedStyle(grabRef.current).display === 'none') return;
    drag.current = { id: e.pointerId, y: e.clientY, t: performance.now(), dy: 0 };
    e.currentTarget.setPointerCapture?.(e.pointerId);
    setPanel('translateY(0px)', 'none');
  };
  const onDragMove = (e: ReactPointerEvent<HTMLElement>) => {
    const d = drag.current;
    if (!d || d.id !== e.pointerId) return;
    d.dy = Math.max(0, e.clientY - d.y);
    setPanel(`translateY(${d.dy}px)`, 'none');
  };
  const onDragEnd = (e: ReactPointerEvent<HTMLElement>) => {
    const d = drag.current;
    if (!d || d.id !== e.pointerId) return;
    drag.current = null;
    const elapsed = Math.max(1, performance.now() - d.t);
    const flick = d.dy >= SHEET_FLICK_MIN_PX && d.dy / elapsed >= SHEET_FLICK_SPEED;
    if (e.type !== 'pointercancel' && !lockedRef.current && (d.dy >= SHEET_CLOSE_PX || flick)) {
      setPanel('translateY(100%)', 'transform 0.2s ease-in');
      closeTimer.current = setTimeout(() => {
        closeTimer.current = null;
        // 내려가는 사이 처리 중이 되었으면 닫지 않고 제자리로 돌린다(창이 화면 밖에 남지 않게).
        if (lockedRef.current) setPanel('translateY(0px)', 'transform 0.2s ease-out');
        else onClose();
      }, 200);
    } else {
      setPanel('translateY(0px)', 'transform 0.2s ease-out');
    }
  };
  const dragHandlers = { onPointerDown: onDragStart, onPointerMove: onDragMove, onPointerUp: onDragEnd, onPointerCancel: onDragEnd };

  if (!open) return null;
  /*
   * 창은 화면 맨 위(테마 루트)에 그린다. 유리 카드(backdrop-filter) 안에 그리면 position: fixed 가 화면이 아니라 그 카드
   * 기준이 되어, 창이 카드 크기에 갇히고 위쪽 바에 가려지거나 아래 버튼이 잘렸다(2026-12-25 배경 사진 미리보기).
   * 날짜 고르기(DateFields)와 같은 방식이다. 테마 루트가 없으면(부품 단위 테스트 등) 예전처럼 그 자리에 그린다.
   */
  const host = document.querySelector('.theme');
  const sheet = (
    <div className="modal" onClick={close}>
      <div ref={panelRef} className="glass modal__panel" role="dialog" aria-modal="true" aria-label={title} onClick={(e) => e.stopPropagation()}>
        <div ref={grabRef} className="modal__grab" data-testid="modal-grab" aria-hidden {...dragHandlers} />
        <h3 className="modal__title" {...dragHandlers}>{title}</h3>
        {children}
      </div>
    </div>
  );
  return host ? createPortal(sheet, host) : sheet;
}

/**
 * 처리 중 표시: '적용 중' 뒤 점이 . → .. → ... 으로 돌아 기다리는 중임을 알린다. 점 자리는 늘 차지해 버튼 폭이 흔들리지 않는다.
 * 움직임 줄이기 설정이면 점 세 개를 그대로 둔다(CSS). 화면 낭독기에는 글자만 한 번 읽힌다.
 */
export function Working({ text }: { text: string }) {
  return (
    <span className="working" role="status">
      {text}
      <span className="working__dots" aria-hidden><i>.</i><i>.</i><i>.</i></span>
    </span>
  );
}

/* ---------- Toasts ---------- */
export function Toasts() {
  const { toasts } = useStore();
  return (
    <div className="toasts" aria-live="polite">
      {toasts.map((t) => (
        <div key={t.id} className="glass toast">{t.text}</div>
      ))}
    </div>
  );
}

/* ---------- live clock ---------- */
export function useNow(intervalMs = 1000) {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const id = setInterval(() => setNow(new Date()), intervalMs);
    return () => clearInterval(id);
  }, [intervalMs]);
  return now;
}

export const hhmm = (d: Date) => d.toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit', hour12: false });

/** local calendar date 'YYYY-MM-DD' (toISOString would give the UTC date) */
export const ymd = (d = new Date()) =>
  `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;

export const won = (n: number) => n.toLocaleString('ko-KR') + '원';
export const sum = (l: { amount: number }[]) => l.reduce((s, x) => s + x.amount, 0);
