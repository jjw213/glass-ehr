import { useState } from 'react';
import { LuPlus } from 'react-icons/lu';
import { PageHead } from '../components/ui';
import { PunchWidget } from '../components/PunchWidget';
import { WeeklyHoursWidget } from '../components/WeeklyHoursWidget';
import { useStore } from '../state/store';

/**
 * 오늘 근무: 출퇴근과 이번 주 근로시간. 잔여 연차·휴가 신청은 휴가 신청 화면(LeavePage) 한 곳에서만 보여 준다
 * (예전 '근태 · 휴가' 화면의 연차 카드가 휴가 신청 화면의 잔여 휴가와 겹쳐서 뺐다, 2026-12-11).
 */
export function AttendancePage() {
  const { go } = useStore();
  const [weeklyRefreshKey, setWeeklyRefreshKey] = useState(0);

  return (
    <>
      <PageHead
        title="오늘 근무"
        sub="출퇴근 기록과 이번 주 근로시간을 확인해요. 잔여 연차와 휴가 신청은 휴가 신청 메뉴에서 해요"
        right={<button className="btn btn--primary" onClick={() => go('leaves')}><LuPlus /> 휴가 신청</button>}
      />

      <div className="grid grid--att">
        {/* 출퇴근(#78): Spring 출퇴근 기록(#28)과 주간 근로시간(#31) 위젯. */}
        <PunchWidget i={1} onPunched={() => setWeeklyRefreshKey((k) => k + 1)} />
        <WeeklyHoursWidget i={2} refreshKey={weeklyRefreshKey} />
      </div>
    </>
  );
}
