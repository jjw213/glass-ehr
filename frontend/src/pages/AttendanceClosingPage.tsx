import { useState, type JSX } from 'react';
import { LuShieldAlert } from 'react-icons/lu';
import { Card, CardHead, MonthField, PageHead, Segmented } from '../components/ui';
import { attendanceCloseApi } from '../api/attendanceClose';
import { seoulToday } from '../api/employees';
import { dailySummaryApi } from '../api/dailySummaries';
import { canViewAttendanceClose, canViewWorkSummary } from '../nav';
import { useData, useStore } from '../state/store';
import { AttendanceMonthCloseTab } from './AttendanceMonthCloseTab';
import { AttendanceSummaryTab } from './AttendanceSummaryTab';

/**
 * 근태관리 > 근태 마감 (#301, 저장소 주인 결정 2026-12-11). 한 메뉴 안에 탭을 두고 주소로 고른다:
 * `#attendanceClosing?tab=summary|close&month=YYYY-MM`. 탭 내용은 탭마다 따로 둔 컴포넌트가 그린다.
 * 근무 집계 탭(첫 탭, #314)은 EMP_READ_ALL, 월 마감 탭은 근태 마감 권한. 권한 없는 탭은 숨기고, 볼 탭이 없으면 메뉴도 숨긴다(nav.ts).
 */
export type ClosingTab = 'summary' | 'close';

interface TabProps {
  permissions: readonly string[]; month: string; onMonth: (m: string) => void; today: string; toast: (text: string) => void;
  /** 볼 수 있는 다른 탭으로 같은 달을 골라 넘어간다(권한 없는 탭이면 undefined) */
  goTab: (t: ClosingTab) => (() => void) | undefined;
}
interface TabDef { id: ClosingTab; label: string; allowed: (permissions: readonly string[]) => boolean; render: (p: TabProps) => JSX.Element }

const TABS: TabDef[] = [
  {
    id: 'summary', label: '근무 집계', allowed: canViewWorkSummary,
    render: (p) => <AttendanceSummaryTab api={dailySummaryApi} toast={p.toast} permissions={p.permissions} month={p.month} />,
  },
  {
    id: 'close', label: '월 마감', allowed: canViewAttendanceClose,
    render: (p) => <AttendanceMonthCloseTab api={attendanceCloseApi} toast={p.toast} permissions={p.permissions} month={p.month} onMonth={p.onMonth} today={p.today} onShowSummary={p.goTab('summary')} />,
  },
];

/** 해시 뒤 `?` 다음의 값들. 예: `#attendanceClosing?tab=close&month=2099-03` */
export function readClosingQuery(hash: string): { tab: string | null; month: string | null } {
  const q = new URLSearchParams(hash.includes('?') ? hash.slice(hash.indexOf('?') + 1) : '');
  const month = q.get('month');
  return { tab: q.get('tab'), month: month && /^\d{4}-(0[1-9]|1[0-2])$/.test(month) ? month : null };
}

/** 다른 탭·화면에서 근태 마감의 한 탭·월로 넘어갈 때 쓰는 주소 */
export const closingHref = (tab: ClosingTab, month: string) => `#attendanceClosing?tab=${tab}&month=${month}`;

function writeQuery(tab: ClosingTab, month: string) {
  try { window.history.replaceState(null, '', closingHref(tab, month)); } catch { /* sandboxed frame */ }
}

export function AttendanceClosingPage() {
  const { me } = useData();
  const { toast } = useStore();
  return <AttendanceClosing permissions={me.permissions} toast={toast} />;
}

export function AttendanceClosing({ permissions, toast, today = seoulToday() }: { permissions: readonly string[]; toast: (text: string) => void; today?: string }) {
  const tabs = TABS.filter((t) => t.allowed(permissions));
  const initial = readClosingQuery(window.location.hash);
  const [tab, setTab] = useState<ClosingTab | null>(() => (tabs.find((t) => t.id === initial.tab) ?? tabs[0])?.id ?? null);
  const [month, setMonth] = useState(initial.month ?? today.slice(0, 7));

  if (tab === null) {
    return (
      <>
        <PageHead title="근태 마감" />
        <Card i={1}>
          <CardHead title="근태 마감 담당자만 볼 수 있어요" sub="근태 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  const current = tabs.find((t) => t.id === tab) ?? tabs[0];
  const choose = (t: ClosingTab) => { setTab(t); writeQuery(t, month); };
  const changeMonth = (m: string) => { if (!m) return; setMonth(m); writeQuery(current.id, m); };

  return (
    <>
      <PageHead
        title="근태 마감"
        sub="근무 집계를 확인하고 달마다 근태를 마감해요"
        right={<label className="field"><span className="field__label">귀속월</span><MonthField value={month} onChange={changeMonth} aria-label="귀속월" /></label>}
      />
      {tabs.length > 1 && (
        <div className="attendance-closing-tabs">
          <Segmented options={tabs.map((t) => t.label)} value={current.label} onChange={(l) => choose(tabs.find((t) => t.label === l)!.id)} />
        </div>
      )}
      {current.render({ permissions, month, onMonth: changeMonth, today, toast, goTab: (t) => (tabs.some((x) => x.id === t) ? () => choose(t) : undefined) })}
    </>
  );
}
