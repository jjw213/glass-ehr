/**
 * 사원 선택 공통 부품(#393). 고른 사람은 위에 이름표로 모으고(많으면 "외 N명"), 이름·사번·부서로 서버 검색해 결과 상자에서 고른다.
 * 결과 상자는 높이가 고정(.list-box)이고 안에서만 스크롤한다. 한 번에 50명씩 불러오고 "더 보기"로 이어 받는다.
 * 볼 수 있는 범위(전체·관할 부서·본인)는 서버(GET /api/employees/search)가 거른다.
 *
 * 키보드: 검색 칸(Tab) → 결과의 체크 칸(Tab·Space) → 더 보기. 이름표의 ✕ 버튼(Enter·Space)으로 뺀다. 검색 칸에서 Esc 는 결과 상자를 닫고,
 * Enter 는 상위 폼을 제출하지 않고 바로 검색한다(급여 수기 입력처럼 폼 안에 있을 때 다른 사원을 찾다가 저장되지 않게).
 */
import { useEffect, useId, useRef, useState } from 'react';
import {
  EMPLOYEE_PAGE_SIZE, employeeSearchApi as defaultApi, type EmployeeSearchApi, type EmployeeSearchItem,
} from '../api/employeeSearch';

export interface EmployeePickerProps {
  /** 화면에 보일 이름(접근성 이름에도 쓴다). */
  label: string;
  value: number[];
  onChange: (ids: number[]) => void;
  /** false 면 한 명만 고른다(고르면 바뀐다). 기본 여러 명. */
  multiple?: boolean;
  /** 이 날짜(YYYY-MM-DD)까지 입사한 사람만 찾는다. */
  hiredBy?: string;
  /** 이 날짜(YYYY-MM-DD)에 재직한 사람만 찾는다(발령일 등). */
  employedOn?: string;
  includeRetired?: boolean;
  /** 결과에서 숨길 사원(다른 목록에 이미 든 사람 등). */
  hidden?: number[];
  disabled?: boolean;
  required?: boolean;
  api?: EmployeeSearchApi;
  /** 검색 칸 id(바깥 label 과 잇는다). */
  inputId?: string;
}

/** 이보다 많이 고르면 이름표는 앞 몇 개와 "외 N명"으로 접는다. */
const CHIP_LIMIT = 8;
const DEBOUNCE_MS = 250;

const employeeLabel = (e: Pick<EmployeeSearchItem, 'name' | 'empNo'>) => `${e.name}(${e.empNo})`;

export function EmployeePicker({
  label, value, onChange, multiple = true, hiredBy, employedOn, includeRetired, hidden, disabled, required, api = defaultApi, inputId,
}: EmployeePickerProps) {
  const autoId = useId();
  const id = inputId ?? `${autoId}-q`;
  const [q, setQ] = useState('');
  const [open, setOpen] = useState(false);
  const [items, setItems] = useState<EmployeeSearchItem[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [expanded, setExpanded] = useState(false);
  const [known, setKnown] = useState<Map<number, EmployeeSearchItem>>(new Map());
  const request = useRef(0);

  const remember = (list: EmployeeSearchItem[]) => setKnown((prev) => {
    if (list.every((e) => prev.has(e.empId))) return prev;
    const next = new Map(prev);
    list.forEach((e) => next.set(e.empId, e));
    return next;
  });

  // 고른 사원 중 이름을 모르는 사람은 한 번에 물어본다(볼 수 없는 id 는 "사원 N"으로 남는다).
  const missing = value.filter((v) => !known.has(v)).join(',');
  useEffect(() => {
    if (!missing) return;
    let alive = true;
    api.byIds(missing.split(',').map(Number)).then((l) => { if (alive) remember(l); }, () => {});
    return () => { alive = false; };
  }, [api, missing]);

  const load = async (nextPage: number, query: string) => {
    const r = ++request.current;
    setBusy(true);
    setError(null);
    try {
      const res = await api.search({ q: query, hiredBy, employedOn, includeRetired, page: nextPage, size: EMPLOYEE_PAGE_SIZE });
      if (r !== request.current) return;
      remember(res.items);
      setItems((prev) => (nextPage === 0 ? res.items : [...prev, ...res.items]));
      setTotal(res.total);
      setPage(nextPage);
    } catch (e) {
      if (r === request.current) setError(e instanceof Error ? e.message : '사원을 불러오지 못했어요');
    } finally {
      if (r === request.current) setBusy(false);
    }
  };

  // 상자를 열었을 때와 검색어·조건이 바뀌었을 때 첫 50명을 다시 받는다(입력이 멈춘 뒤).
  useEffect(() => {
    if (!open) return;
    const t = setTimeout(() => { void load(0, q); }, q ? DEBOUNCE_MS : 0);
    return () => clearTimeout(t);
    // load 는 매 렌더 새로 만들어지므로 넣지 않는다(조건이 바뀔 때만 다시 받는다).
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, q, hiredBy, employedOn, includeRetired, api]);

  const nameOf = (empId: number) => { const e = known.get(empId); return e ? employeeLabel(e) : `사원 ${empId}`; };
  const toggle = (empId: number, on: boolean) => {
    if (!multiple) { onChange(on ? [empId] : []); if (on) setOpen(false); return; }
    onChange(on ? [...value, empId] : value.filter((x) => x !== empId));
  };
  const hide = new Set(hidden ?? []);
  const shown = items.filter((e) => !hide.has(e.empId));
  const chips = expanded || value.length <= CHIP_LIMIT ? value : value.slice(0, CHIP_LIMIT);
  const rest = value.length - chips.length;

  return (
    <div className="emp-picker">
      {value.length > 0 && (
        <ul className={expanded && value.length > CHIP_LIMIT ? 'emp-picker__chips list-box' : 'emp-picker__chips'} aria-label={`${label} 고른 사원`}>
          {chips.map((empId) => (
            <li key={empId} className="emp-chip">
              <span>{nameOf(empId)}</span>
              <button type="button" className="emp-chip__x" aria-label={`${label}에서 ${nameOf(empId)} 빼기`} disabled={disabled}
                onClick={() => onChange(value.filter((x) => x !== empId))}>✕</button>
            </li>
          ))}
          {value.length > CHIP_LIMIT && (
            <li>
              <button type="button" className="btn btn--ghost" aria-expanded={expanded} onClick={() => setExpanded(!expanded)}>
                {expanded ? '접기' : `외 ${rest}명`}
              </button>
            </li>
          )}
        </ul>
      )}
      <div className="emp-picker__find">
        <input id={id} className="input" type="search" autoComplete="off" disabled={disabled}
          required={required && value.length === 0}
          placeholder={multiple ? '이름·사번·부서로 찾기' : value.length ? '다른 사원 찾기' : '이름·사번·부서로 찾기'}
          aria-label={inputId ? undefined : `${label} 사원 찾기`} aria-expanded={open} aria-controls={`${autoId}-box`}
          value={q} onFocus={() => setOpen(true)}
          onChange={(e) => { setQ(e.target.value); setOpen(true); }}
          onKeyDown={(e) => {
            if (e.key === 'Escape' && open) { e.preventDefault(); setOpen(false); }
            if (e.key === 'Enter' && !e.nativeEvent.isComposing) { e.preventDefault(); setOpen(true); void load(0, q); }
          }} />
        {multiple && <span className="muted sm nowrap">{value.length}명 고름</span>}
      </div>
      {open && (
        <div id={`${autoId}-box`} className="emp-picker__box list-box" role="group" aria-label={`${label} 검색 결과`} aria-busy={busy}>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          {!error && !busy && shown.length === 0 && <p className="muted">찾는 사원이 없어요</p>}
          {shown.map((e) => (
            <label key={e.empId} className="check emp-picker__row">
              <input type={multiple ? 'checkbox' : 'radio'} name={multiple ? undefined : `${autoId}-pick`} disabled={disabled}
                checked={value.includes(e.empId)} onChange={(ev) => toggle(e.empId, ev.target.checked)} />
              <span>{employeeLabel(e)}</span>
              {e.deptName && <span className="muted sm">{e.deptName}</span>}
              {e.retireDate && <span className="badge">퇴직</span>}
            </label>
          ))}
          <p className="emp-picker__more muted sm" aria-live="polite">
            {busy ? '불러오는 중…' : `${total.toLocaleString('ko-KR')}명 중 ${Math.min(items.length, total).toLocaleString('ko-KR')}명`}
          </p>
          {!busy && items.length < total && (
            <button type="button" className="btn btn--ghost" onClick={() => { void load(page + 1, q); }}>
              더 보기 ({(total - items.length).toLocaleString('ko-KR')}명 남음)
            </button>
          )}
        </div>
      )}
    </div>
  );
}
