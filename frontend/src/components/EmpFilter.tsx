/**
 * 사원 필터 공통 부품(2026-12-30). 사원을 select 로 길게 늘어놓지 않고, 이름·사번 일부를 쳐서 화면에 이미 있는 사원 중에서 고른다.
 * 회사 전체에서 찾을 때는 EmployeePicker(여러 명·한 명)나 EmpNoInput(사번 칸)을 쓴다 — 이 부품은 목록 화면의 필터용.
 *
 * 키보드: ↓/↑ 로 후보를 옮기고 Enter 로 고른다(후보가 하나면 Enter 로 바로). Esc 는 목록을 닫는다. 칸을 비우면 '사원 전체'.
 */
import { useEffect, useId, useMemo, useState } from 'react';

export interface EmpFilterItem { empId: number; empNo: string; name: string }

const LIMIT = 8;

export const empLabel = (e: EmpFilterItem) => `${e.name}(${e.empNo})`;

/** 이름·사번에 검색어가 들어 있는지(대소문자·공백 무시). */
export const matchesEmp = (e: EmpFilterItem, q: string) => {
  const s = q.replace(/\s+/g, '').toLowerCase();
  return !s || e.name.replace(/\s+/g, '').toLowerCase().includes(s) || e.empNo.toLowerCase().includes(s);
};

export function EmpFilter({ emps, value, onChange, ariaLabel = '사원 필터', placeholder = '사원 이름·사번', disabled }: {
  emps: EmpFilterItem[];
  value: number | undefined;
  onChange: (empId: number | undefined) => void;
  ariaLabel?: string;
  placeholder?: string;
  disabled?: boolean;
}) {
  const listId = useId();
  const chosen = value == null ? undefined : emps.find((e) => e.empId === value);
  const [q, setQ] = useState(chosen ? empLabel(chosen) : '');
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);

  // 밖에서 바뀐 값(초기화·다른 차수)을 칸에 반영
  useEffect(() => { setQ(chosen ? empLabel(chosen) : ''); }, [chosen?.empId]); // eslint-disable-line react-hooks/exhaustive-deps

  const items = useMemo(() => emps.filter((e) => matchesEmp(e, q)).slice(0, LIMIT), [emps, q]);
  const shown = open && items.length > 0 && !(chosen && q === empLabel(chosen));

  const pick = (e: EmpFilterItem) => { setQ(empLabel(e)); setOpen(false); setActive(-1); onChange(e.empId); };

  return (
    <div className="empno-input">
      <input type="search" className="input" value={q} autoComplete="off" disabled={disabled} aria-label={ariaLabel}
        placeholder={placeholder} role="combobox" aria-expanded={shown} aria-controls={listId} aria-autocomplete="list"
        aria-activedescendant={shown && active >= 0 ? `${listId}-${active}` : undefined}
        onChange={(e) => {
          setQ(e.target.value);
          setOpen(true);
          setActive(-1);
          if (!e.target.value.trim()) onChange(undefined);
        }}
        onFocus={() => setOpen(true)}
        onBlur={() => setTimeout(() => setOpen(false), 150)}
        onKeyDown={(e) => {
          if (e.key === 'Escape') { setOpen(false); return; }
          if (!shown) return;
          if (e.key === 'ArrowDown') { e.preventDefault(); setActive((a) => (a + 1) % items.length); }
          else if (e.key === 'ArrowUp') { e.preventDefault(); setActive((a) => (a <= 0 ? items.length - 1 : a - 1)); }
          else if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
            const target = active >= 0 ? items[active] : items.length === 1 ? items[0] : undefined;
            if (target) { e.preventDefault(); pick(target); }
          }
        }} />
      {shown && (
        <ul id={listId} className="empno-input__list list-box" role="listbox" aria-label="사원 후보">
          {items.map((e, i) => (
            <li key={e.empId} id={`${listId}-${i}`} role="option" aria-selected={i === active}
              className={i === active ? 'empno-input__opt active' : 'empno-input__opt'}
              onMouseDown={(ev) => { ev.preventDefault(); pick(e); }}>
              <b>{e.name}</b> <span className="num">{e.empNo}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
