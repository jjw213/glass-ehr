/**
 * 사번 입력칸 + 자동 완성(2026-12-27). 사번을 직접 쳐도 되고, 이름·사번·부서 일부를 치면 아래에 맞는 사원(최대 8명)이 떠서 고르면
 * 사번이 들어간다. 볼 수 있는 범위는 서버(GET /api/employees/search)가 거른다. 여러 명을 고르는 곳은 EmployeePicker 를 쓴다.
 *
 * 키보드: ↓/↑ 로 후보를 옮기고 Enter 로 고른다(후보가 없으면 Enter 는 폼 제출 그대로). Esc 는 목록을 닫는다.
 */
import { useEffect, useId, useRef, useState } from 'react';
import { employeeSearchApi as defaultApi, type EmployeeSearchApi, type EmployeeSearchItem } from '../api/employeeSearch';

const LIMIT = 8;
const DEBOUNCE_MS = 250;

export function EmpNoInput({ value, onChange, api = defaultApi, includeRetired, disabled, id, ariaLabel }: {
  value: string;
  onChange: (empNo: string) => void;
  api?: EmployeeSearchApi;
  includeRetired?: boolean;
  disabled?: boolean;
  id?: string;
  ariaLabel?: string;
}) {
  const listId = useId();
  const [open, setOpen] = useState(false);
  const [items, setItems] = useState<EmployeeSearchItem[]>([]);
  const [active, setActive] = useState(-1);
  const request = useRef(0);
  const q = value.trim();

  useEffect(() => {
    if (!open || !q) { setItems([]); return; }
    const r = ++request.current;
    const t = setTimeout(() => {
      api.search({ q, includeRetired, page: 0, size: LIMIT }).then((res) => {
        if (r !== request.current) return;
        // 이미 정확한 사번을 쳤고 그 한 명뿐이면 목록을 띄우지 않는다
        const list = res.items.length === 1 && res.items[0].empNo === q ? [] : res.items;
        setItems(list);
        setActive(-1);
      }, () => { if (r === request.current) setItems([]); });
    }, DEBOUNCE_MS);
    return () => clearTimeout(t);
  }, [api, q, open, includeRetired]);

  const pick = (e: EmployeeSearchItem) => { onChange(e.empNo); setOpen(false); setItems([]); };
  const shown = open && items.length > 0;

  return (
    <div className="empno-input">
      <input id={id} className="input" value={value} autoComplete="off" disabled={disabled} aria-label={ariaLabel}
        placeholder="사번 또는 이름" role="combobox" aria-expanded={shown} aria-controls={listId} aria-autocomplete="list"
        aria-activedescendant={shown && active >= 0 ? `${listId}-${active}` : undefined}
        onChange={(e) => { onChange(e.target.value); setOpen(true); }}
        onFocus={() => setOpen(true)}
        onBlur={() => setTimeout(() => setOpen(false), 150)}
        onKeyDown={(e) => {
          if (!shown) return;
          if (e.key === 'ArrowDown') { e.preventDefault(); setActive((a) => (a + 1) % items.length); }
          else if (e.key === 'ArrowUp') { e.preventDefault(); setActive((a) => (a <= 0 ? items.length - 1 : a - 1)); }
          else if (e.key === 'Enter' && active >= 0 && !e.nativeEvent.isComposing) { e.preventDefault(); pick(items[active]); }
          else if (e.key === 'Escape') { e.preventDefault(); setOpen(false); }
        }} />
      {shown && (
        <ul id={listId} className="empno-input__list list-box" role="listbox" aria-label="사원 후보">
          {items.map((e, i) => (
            <li key={e.empId} id={`${listId}-${i}`} role="option" aria-selected={i === active}
              className={i === active ? 'empno-input__opt active' : 'empno-input__opt'}
              onMouseDown={(ev) => { ev.preventDefault(); pick(e); }}>
              <b>{e.name}</b> <span className="num">{e.empNo}</span>
              {e.deptName && <span className="muted sm"> {e.deptName}</span>}
              {e.retireDate && <span className="badge">퇴직</span>}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
