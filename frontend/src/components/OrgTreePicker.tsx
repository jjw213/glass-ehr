/**
 * 조직 선택 공통 부품(#393). 접고 펴는 트리에서 체크로 고르고, 검색하면 이름이 맞는 조직과 그 상위 조직만 보인다.
 * 트리는 높이가 고정된 상자(.list-box) 안에서만 스크롤한다. 조직 목록은 쓰는 쪽이 flattenDepts 로 펼쳐 넘긴다.
 *
 * 키보드: 검색 칸 → 펼치기 버튼(Enter·Space) · 체크 칸(Space)을 Tab 으로 오간다.
 */
import { useMemo, useState, type ReactNode } from 'react';
import type { FlatDept } from '../api/employees';

export interface OrgTreePickerProps {
  label: string;
  depts: FlatDept[];
  /** 고른 조직의 값(기본은 부서코드). */
  values: string[];
  onToggle: (value: string, on: boolean) => void;
  pickValue?: (d: FlatDept) => string;
  disabled?: boolean;
  /** 상자 아래에 붙일 것(하위 조직 포함 체크 등). */
  children?: ReactNode;
}

const byCode = (d: FlatDept) => d.deptCode;

export function OrgTreePicker({ label, depts, values, onToggle, pickValue = byCode, disabled, children }: OrgTreePickerProps) {
  const [q, setQ] = useState('');
  const parents = useMemo(() => new Set(depts.flatMap((d) => d.ancestors.slice(-1))), [depts]);
  // 직접 접고 펴기 전에는 맨 위 조직과 이미 고른 조직의 상위만 펼친다(조직 목록이 늦게 와도 맞게 계산).
  const [touched, setOpen] = useState<Set<number> | null>(null);
  const open = touched ?? new Set(depts.filter((d) => values.includes(pickValue(d))).flatMap((d) => d.ancestors));
  const needle = q.trim().toLowerCase();
  const matched = useMemo(() => {
    if (!needle) return null;
    const keep = new Set<number>();
    depts.filter((d) => d.name.toLowerCase().includes(needle) || d.deptCode.toLowerCase().includes(needle))
      .forEach((d) => { keep.add(d.deptId); d.ancestors.forEach((a) => keep.add(a)); });
    return keep;
  }, [depts, needle]);
  const shown = matched
    ? depts.filter((d) => matched.has(d.deptId))
    : depts.filter((d) => d.ancestors.every((a) => open.has(a)));
  const flip = (deptId: number) => setOpen(() => {
    const next = new Set(open);
    if (!next.delete(deptId)) next.add(deptId);
    return next;
  });

  return (
    <fieldset className="org-picker">
      <legend className="sr-only">{label}</legend>
      <div className="target-rule__find">
        <input className="input" type="search" placeholder="조직 이름으로 찾기" aria-label={`${label} 찾기`} value={q}
          disabled={disabled} onChange={(e) => setQ(e.target.value)} />
        <span className="muted sm nowrap">{values.length}개 고름</span>
      </div>
      <ul className="org-picker__tree list-box" aria-label={`${label} 조직도`}>
        {depts.length === 0 && <li className="muted">고를 수 있는 조직이 없어요</li>}
        {matched && shown.length === 0 && <li className="muted">찾는 조직이 없어요</li>}
        {shown.map((d) => {
          const hasKids = parents.has(d.deptId);
          const isOpen = matched !== null || open.has(d.deptId);
          return (
            <li key={d.deptId} className="org-picker__node" style={{ paddingLeft: d.depth * 16 }}>
              {hasKids && !matched ? (
                <button type="button" className="org-picker__twist" aria-expanded={isOpen}
                  aria-label={`${d.name} ${isOpen ? '접기' : '펼치기'}`} onClick={() => flip(d.deptId)}>{isOpen ? '▾' : '▸'}</button>
              ) : <span className="org-picker__twist" aria-hidden="true" />}
              <label className="check">
                <input type="checkbox" disabled={disabled} checked={values.includes(pickValue(d))}
                  onChange={(e) => onToggle(pickValue(d), e.target.checked)} />
                {d.name}
              </label>
            </li>
          );
        })}
      </ul>
      {children}
    </fieldset>
  );
}
