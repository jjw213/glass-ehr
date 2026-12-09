import { useEffect, useState } from 'react';
import { LuPlus, LuCoffee } from 'react-icons/lu';
import { Card, CardHead, PageHead } from '../components/ui';
import { PunchWidget } from '../components/PunchWidget';
import { WeeklyHoursWidget } from '../components/WeeklyHoursWidget';
import { leaveApi, type BalanceView, type LeaveApi } from '../api/leave';
import { useData, useStore } from '../state/store';

export function AttendancePage() {
  const { go } = useStore();
  const { me } = useData();
  const [weeklyRefreshKey, setWeeklyRefreshKey] = useState(0);

  return (
    <>
      <PageHead
        title="근태 · 휴가"
        sub="출퇴근 기록과 남은 연차를 확인하고 휴가를 신청하세요"
        right={<button className="btn btn--primary" onClick={() => go('leaves')}><LuPlus /> 휴가 신청</button>}
      />

      <div className="grid grid--att">
        {/* 출퇴근(#78): Node /api/attendance/toggle 대신 Spring 출퇴근 기록(#28)과 주간 근로시간(#31) 위젯을 쓴다. */}
        <PunchWidget i={1} onPunched={() => setWeeklyRefreshKey((k) => k + 1)} />
        <WeeklyHoursWidget i={2} refreshKey={weeklyRefreshKey} />
        <AnnualLeaveCard i={3} api={leaveApi} empId={me.empId} onOpen={() => go('leaves')} />
      </div>
    </>
  );
}

/**
 * 잔여 연차(#79). Node 샘플 숫자 대신 Spring 연차 원장 계산값(GET /api/attendance/leaves/balance)을 그대로 보여 준다.
 * 결재 중인 신청도 서버가 미리 뺀 값이다. 신청·내 신청 목록은 휴가 신청 화면(LeavePage)에서 한다.
 */
export function AnnualLeaveCard({ i, api, empId, onOpen }: { i: number; api: LeaveApi; empId: number | null; onOpen: () => void }) {
  const [balance, setBalance] = useState<BalanceView | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (empId == null) return;
    let alive = true;
    api.balance(empId).then((b) => { if (alive) { setBalance(b); setError(null); } },
      (e: unknown) => { if (alive) setError(e instanceof Error ? e.message : '잔여 연차를 불러오지 못했어요'); });
    return () => { alive = false; };
  }, [api, empId]);

  return (
    <Card i={i} className="leave-card">
      <CardHead title="연차 현황" sub={balance ? `${balance.asOf} 기준 · 결재 중인 신청도 미리 뺐어요` : undefined} right={<LuCoffee className="muted" />} />
      {empId == null ? (
        <p className="muted">사원과 연결된 계정만 연차를 볼 수 있어요</p>
      ) : error ? (
        <p className="badge badge--red" role="alert">{error}</p>
      ) : !balance ? (
        <p className="muted">불러오는 중…</p>
      ) : (
        <div className="ring">
          <div className="ring__center" aria-label="오늘 쓸 수 있는 연차">
            <strong>{balance.annualRemainingToday}</strong><span className="muted sm">일 남음</span>
          </div>
        </div>
      )}
      <button className="link" onClick={onOpen}>휴가 신청 · 내 신청 보기 →</button>
    </Card>
  );
}
