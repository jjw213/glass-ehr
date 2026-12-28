import { useEffect, useState } from 'react';
import { LuUsers, LuBriefcase, LuFileCheck, LuArrowUpRight, LuDownload, LuWallet } from 'react-icons/lu';
import type { IconType } from 'react-icons';
import { Card, CardHead, PageHead, Segmented, Sparkline, Badge, Avatar, vars, cx } from '../components/ui';
import { PunchWidget } from '../components/PunchWidget';
import { WeeklyHoursWidget } from '../components/WeeklyHoursWidget';
import { LicenseExpiryWidget } from '../components/LicenseExpiryWidget';
import { ContractDeliveryNotice } from '../components/ContractDeliveryNotice';
import { useData, useStore } from '../state/store';
import type { TrendPoint } from '../api';
import { moduleEnabled } from '../nav';
import { greetingName } from '../lib/avatarText';
import { shortDateTime } from '../api/overtime';
import { payslipApi, monthLabel, type PayslipApi } from '../api/payslips';

const PERIODS = ['7개월', '1년(분기)'] as const;
type Period = (typeof PERIODS)[number];

/** 12 monthly points → 4 groups of 3 months */
const quarters = (t: TrendPoint[]): TrendPoint[] =>
  [0, 3, 6, 9].map((i) => ({
    m: `${t[i].m.replace('월', '')}~${t[i + 2].m}`,
    hire: t[i].hire + t[i + 1].hire + t[i + 2].hire,
    leave: t[i].leave + t[i + 1].leave + t[i + 2].leave,
  }));

function greeting(h: number) {
  if (h < 5) return '늦은 시간까지 고생 많아요';
  if (h < 12) return '좋은 아침이에요';
  if (h < 18) return '좋은 오후예요';
  return '좋은 저녁이에요';
}

interface Stat { label: string; value: string; change: string; up: boolean; icon: IconType; color: string; spark: number[] }

export function HomePage() {
  const { pendingCount, pendingApprovals, go, toast } = useStore();
  const { me, dashboard: db } = useData();
  const [period, setPeriod] = useState<Period>('7개월');
  const [weeklyHoursRefreshKey, setWeeklyHoursRefreshKey] = useState(0);
  // 인원 요약(#77)은 Spring /api/dashboard/summary. 볼 권한(전체·부서장)이 없으면 null 이라 인원 카드·추이를 숨긴다.
  // 휴가·부재, 다가오는 일정, 공지사항은 Spring 에 아직 기능이 없어 숨긴다(옮기는 이슈에서 다시 넣는다).
  const t: TrendPoint[] = (db?.trend ?? []).map((p) => ({ m: `${Number(p.month.slice(5, 7))}월`, hire: p.hire, leave: p.leave }));
  // headcount at the end of each of the last 7 months, walking back from today
  const net = t.map((p) => p.hire - p.leave);
  const hc = db ? t.map((_, i) => db.headcount - net.slice(i + 1).reduce((s, x) => s + x, 0)).slice(-7) : [];
  const rate = db?.headcount ? Math.round((db.presentToday / db.headcount) * 100) : 0;
  // 근태 모듈이 꺼진 고객사(#154·#287)는 출퇴근 위젯·'오늘 출근' 카드를 숨긴다.
  const attendanceEnabled = moduleEnabled('attendance', me.modules);
  // 급여 모듈을 구독한 고객사만 급여명세서 카드를 마운트한다(#421). 미구독이면 급여 API 를 부르지도 않는다.
  const payrollEnabled = moduleEnabled('payroll', me.modules);

  const stats: Stat[] = [
    ...(db ? [
      { label: '재직 인원', value: `${db.headcount}`, change: `+${db.hiredThisMonth} 이번 달`, up: true, icon: LuUsers, color: '#f59e0b', spark: hc },
      ...(attendanceEnabled ? [{ label: '오늘 출근', value: `${db.presentToday}`, change: `출근율 ${rate}%`, up: rate >= 80, icon: LuBriefcase, color: '#4ade80', spark: [rate - 6, rate - 2, rate - 4, rate + 1, rate - 3, rate] }] : []),
    ] : []),
    { label: '내 결재 대기', value: `${pendingCount}`, change: pendingCount ? '처리가 필요해요' : '모두 처리했어요', up: !pendingCount, icon: LuFileCheck, color: '#f472b6', spark: [3, 5, 4, 6, 8, 6, pendingCount] },
  ];

  const data = period === '7개월' || t.length !== 12 ? t.slice(-7) : quarters(t);
  const max = Math.max(0, ...data.map((d) => d.hire)) + 1;
  // 결재 대기는 Spring 결재함의 내 차례 문서(#79, store.pendingApprovals)
  const pending = pendingApprovals.slice(0, 3);

  return (
    <>
      <PageHead
        title={<>{greeting(new Date().getHours())}, {greetingName(me.name)}님</>}
        sub="오늘 회사에서 일어나는 일을 한눈에 볼 수 있어요"
        right={
          <>
            <Segmented options={PERIODS} value={period} onChange={setPeriod} small />
            <button className="glass pill" onClick={() => toast('데모에서는 내보내기를 지원하지 않아요')}><LuDownload /> 내보내기</button>
          </>
        }
      />

      <div className="grid grid--stats">
        {stats.map((s, i) => (
          <Card key={s.label} i={i + 1} className="stat">
            <div className="stat__top">
              <span className="chip-icon" style={{ background: s.color + '33', color: s.color }}><s.icon /></span>
              <LuArrowUpRight className="stat__arrow" />
            </div>
            <p className="muted sm">{s.label}</p>
            <strong className="stat__value">{s.value}</strong>
            <div className="stat__foot">
              <Badge tone={s.up ? 'green' : 'amber'}>{s.change}</Badge>
              <Sparkline data={s.spark} color={s.color} />
            </div>
          </Card>
        ))}
      </div>

      {/* 출퇴근 위젯(#28): 내 오늘 출근 시각·근무 경과 시간, 출근·퇴근 버튼 */}
      {attendanceEnabled && (
        <div className="grid grid--home">
          <PunchWidget i={5} onPunched={() => setWeeklyHoursRefreshKey((key) => key + 1)} />
          {/* 주 52시간 위젯(#31): 내 이번 주 누적 근로시간 게이지, 부서장·인사는 부서별 표 */}
          <WeeklyHoursWidget i={6} refreshKey={weeklyHoursRefreshKey} />
        </div>
      )}

      {payrollEnabled && (
        <div className="grid grid--home">
          <PayslipHomeCard i={7} onOpen={() => go('payroll')} />
        </div>
      )}

      {/* 근로계약서 확인 알림(#296): 전자 교부된 계약서가 확인 대기면 표시, 없으면 스스로 숨긴다. */}
      <div className="grid grid--home">
        <ContractDeliveryNotice i={7} onOpen={() => go('certificates')} />
      </div>

      {/* 자격 만료 위젯(#292): 30일 안에 만료되는 자격. 인사 권한이 없으면 위젯이 스스로 숨긴다. */}
      <div className="grid grid--home">
        <LicenseExpiryWidget i={7} />
      </div>

      {db && <div className="grid grid--home">
        <Card i={5} className="span-2">
          <CardHead
            title="입사 · 퇴사 추이"
            sub={period === '7개월' ? '최근 7개월' : '최근 1년, 3개월 단위'}
            right={<div className="legend"><span><i className="lg-hire" />입사</span><span><i className="lg-leave" />퇴사</span></div>}
          />
          <div className="bars" key={period}>
            {data.map((d, i) => (
              <div key={d.m} className={cx('bars__col', i === data.length - 1 && 'now')} style={vars({ i })}>
                <div className="bars__stack">
                  <span className="bars__tip">입사 {d.hire} · 퇴사 {d.leave}</span>
                  <span className="bar bar--hire" style={vars({ h: `${(d.hire / max) * 100}%` })} />
                  <span className="bar bar--leave" style={vars({ h: `${(d.leave / max) * 100}%` })} />
                </div>
                <span className="bars__label">{d.m}</span>
              </div>
            ))}
          </div>
        </Card>
      </div>}

      <div className="grid grid--home">
        <Card i={7} className="span-2">
          <CardHead title="결재 대기" sub={`${pendingCount}건이 기다리고 있어요`} right={<button className="link" onClick={() => go('approvals')}>전체 보기 →</button>} />
          <ul className="list">
            {pending.map((a) => (
              <li key={a.approvalId} className="list__row" onClick={() => go('approvals')}>
                <Avatar name={a.requester.name} size={34} />
                <div className="grow">
                  <strong>{a.title}</strong>
                  <span className="muted sm">{a.requester.name} · {a.requestTypeLabel} · {shortDateTime(a.submittedAt)}</span>
                </div>
                <Badge tone="amber">대기</Badge>
              </li>
            ))}
            {pending.length === 0 && <li className="muted">대기 중인 결재가 없어요 🎉</li>}
          </ul>
        </Card>
      </div>
    </>
  );
}

/**
 * 홈 급여명세서 카드(#421). 회사가 공개한 내 최근 명세서의 귀속월만 보여 준다 — 금액은 홈에 두지 않는다.
 * 데모 모드는 샘플 명세(useData().payslips)를 쓴다.
 */
export function PayslipHomeCard({ i, onOpen, api = payslipApi }: { i: number; onOpen: () => void; api?: PayslipApi }) {
  const { payslips: demo } = useData();
  const [latest, setLatest] = useState<string | null | undefined>(undefined);
  useEffect(() => {
    if (demo != null) { setLatest(demo[0]?.month ?? null); return; }
    let alive = true;
    api.mine().then(
      (l) => { if (alive) setLatest(l[0] ? `${monthLabel(l[0].payMonth)} ${l[0].runName}` : null); },
      () => { if (alive) setLatest(null); },
    );
    return () => { alive = false; };
  }, [api, demo]);
  return (
    <Card i={i} className="span-2">
      <CardHead
        title="급여명세서"
        sub={latest === undefined ? '불러오는 중이에요' : latest ? `${latest} 명세서가 나왔어요` : '아직 발급된 급여명세서가 없어요'}
        right={<button type="button" className="link" onClick={onOpen}><LuWallet /> 열어 보기 →</button>}
      />
    </Card>
  );
}
