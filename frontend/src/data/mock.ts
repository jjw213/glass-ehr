/* Sample data for the in-browser demo API (src/api/mock.ts). */
import type { Payslip, PayLine, TrendPoint } from '../api/types';

/** 데모 계정 로그인 아이디(api/mock.ts 로그인과 같게). */
export const DEMO_LOGIN_ID = 'hr';

const months = Array.from({ length: 12 }, (_, i) => new Date(new Date().getFullYear(), new Date().getMonth() - 11 + i, 1).getMonth() + 1);
/** 데모 홈 요약(api/mock.ts 가 Spring /api/dashboard/summary 모양으로 바꾼다). */
export const DASHBOARD: { headcount: number; hiredThisMonth: number; presentToday: number; trend: TrendPoint[] } = {
  headcount: 128, hiredThisMonth: 7, presentToday: 117,
  trend: months.map((m, i) => ({ m: `${m}월`, hire: [2, 4, 3, 1, 5, 3, 2, 4, 6, 3, 5, 7][i], leave: [1, 0, 2, 1, 1, 2, 1, 3, 1, 2, 1, 1][i] })),
};

function makePayslip(month: string, payMonth: string, payDate: string, overtime: number, bonus = 0): Payslip {
  const earnings: PayLine[] = [
    { label: '기본급', amount: 4_200_000 }, { label: '직책수당', amount: 300_000 },
    { label: '식대 (비과세)', amount: 200_000 }, { label: '연장근로수당', amount: overtime },
  ];
  if (bonus) earnings.push({ label: '성과급', amount: bonus });
  const taxable = earnings.filter((e) => !e.label.includes('비과세')).reduce((s, e) => s + e.amount, 0);
  const r10 = (n: number) => Math.floor(n / 10) * 10;
  const health = r10(taxable * 0.03545), tax = r10(taxable * 0.052);
  return {
    month, payMonth, payDate, earnings,
    deductions: [
      { label: '국민연금', amount: r10(taxable * 0.045) }, { label: '건강보험', amount: health },
      { label: '장기요양보험', amount: r10(health * 0.1295) }, { label: '고용보험', amount: r10(taxable * 0.009) },
      { label: '소득세', amount: tax }, { label: '지방소득세', amount: r10(tax * 0.1) },
    ],
  };
}
export const PAYSLIPS: Payslip[] = [
  makePayslip('2026년 10월', '2026-10', '2026-10-24', 412_000, 800_000),
  makePayslip('2026년 9월', '2026-09', '2026-09-25', 286_000),
  makePayslip('2026년 8월', '2026-08', '2026-08-25', 198_000),
  makePayslip('2026년 7월', '2026-07', '2026-07-24', 350_000),
  makePayslip('2026년 6월', '2026-06', '2026-06-25', 120_000),
];

/**
 * 데모 메시지 대화방(#80). 참여자는 데모 사원(data/org.ts DEMO_EMPLOYEES)의 empId, 데모 계정 본인은 3.
 * 메시지: [보낸 사원, 본문, 며칠 전, 시:분]. readBySelf=false 인 남의 메시지는 안 읽음.
 */
export const DEMO_THREADS: { id: number; members: number[]; msgs: [number, string, number, string, boolean][] }[] = [
  { id: 1, members: [3, 2], msgs: [
    [2, '연말정산 공지 초안 공유드려요.', 0, '09:12', false],
    [2, '일정표는 다음 주 금요일까지 확정하면 될 것 같아요. 확인 부탁드립니다!', 0, '09:13', false],
  ] },
  { id: 2, members: [3, 6], msgs: [
    [6, '채용 요청 건 결재 올렸습니다.', 1, '15:10', true],
    [3, '확인했어요. 직무 설명 초안도 같이 보내주실 수 있을까요?', 1, '15:22', true],
    [6, '네 오늘 중으로 정리해서 드릴게요.', 0, '08:40', false],
  ] },
  { id: 3, members: [3, 8, 9], msgs: [
    [3, '온보딩 일정 공유드려요.', 3, '10:00', true],
    [9, '감사합니다 🙏', 3, '10:05', true],
  ] },
];
