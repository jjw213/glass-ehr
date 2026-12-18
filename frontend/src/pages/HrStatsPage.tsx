import { useEffect, useMemo, useState } from 'react';
import { LuDownload } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, MonthField, PageHead, Segmented } from '../components/ui';
import { codeApi as defaultCodeApi, CODE_GROUP, type Code, type CodeApi } from '../api/codes';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import { shiftMonth } from '../api/attendanceStatus';
import {
  httpHrStatsApi, type CountRow, type DeptCount, type HeadcountQuery, type HeadcountView,
  type HrStatsApi, type MonthRow, type TrendsQuery, type TrendsView,
} from '../api/hrStats';
import { seoulToday } from '../lib/orgTree';

/**
 * 인사관리 > 기본 인원현황 (#293, 통계 모듈의 첫 단계).
 * - 기준일 인원: 부서(하위 포함 선택)·고용형태·사업장·성별·직급·직책별 집계, 휴직자는 따로 표시.
 *   확정 발령 이력 기준이라 전보·퇴직이 반영된 과거 기준일도 맞다(서버 HrStatsService).
 * - 기간 추이: 월별 입사·퇴사·순증, 퇴직 사유별, 이직률(기간 퇴사자 ÷ 평균 인원).
 * - 권한: 인사담당(EMP_READ_ALL)은 법인 전체, 부서장(EMP_READ_DEPT)은 맡은 부서·하위. 범위 검사는 서버가 하고
 *   부서 선택지도 보는 범위만큼만 오므로 화면은 역할을 따로 가리지 않는다(메뉴 표시는 nav.ts의 permission).
 * - 내려받기는 집계 CSV(개인 데이터 없음). 표가 정답이고 차트는 모양만 본다.
 * 이슈 본문의 '근로자 유형'은 사원 테이블에 별도 열이 없어 고용형태(EMPLOYMENT_TYPE)로 집계한다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const monthText = (m: string) => `${Number(m.slice(0, 4))}년 ${Number(m.slice(5, 7))}월`;
const GENDERS: { value: '' | 'M' | 'F'; label: string }[] = [{ value: '', label: '전체' }, { value: 'M', label: '남성' }, { value: 'F', label: '여성' }];
/** 차트 색 — 어두운 유리 표면에서 팔레트 검증(명도·색각이상 분리·대비) 통과한 값. */
const CHART = { hires: '#059669', retirements: '#ea580c', headcount: '#7dd3fc' };
const TREND_MONTHS = 6;
/**
 * 기준일 집계 탭(#335) — 한 번에 표 하나만 보여 준다. '근로자 유형'은 별도 열이 없어 고용형태 탭이 겸한다(위 주석).
 * 휴대폰에서 탭이 넘치면 가로 스크롤(Segmented scroll).
 */
const COUNT_TABS = ['부서', '고용형태', '사업장', '직급', '직책', '성별'] as const;
type CountTab = (typeof COUNT_TABS)[number];
const countRows = (h: HeadcountView, tab: CountTab): readonly (CountRow | DeptCount)[] => ({
  부서: h.byDept, 고용형태: h.byEmploymentType, 사업장: h.bySite, 직급: h.byGrade, 직책: h.byTitle, 성별: h.byGender,
})[tab];

export function HrStatsPage({ api = httpHrStatsApi, save = saveFile, codeApi = defaultCodeApi }: {
  api?: HrStatsApi; save?: (f: DownloadedFile) => void; codeApi?: CodeApi;
}) {
  const [asOf, setAsOf] = useState(seoulToday());
  const [deptId, setDeptId] = useState<number | null>(null);
  const [includeSub, setIncludeSub] = useState(true);
  const [employmentTypeCode, setEmploymentType] = useState('');
  const [siteCode, setSiteCode] = useState('');
  const [gender, setGender] = useState<'' | 'M' | 'F'>('');
  const [gradeCode, setGradeCode] = useState('');
  const [titleCode, setTitleCode] = useState('');
  const [head, setHead] = useState<HeadcountView | null>(null);
  const [headError, setHeadError] = useState<string | null>(null);
  const [codes, setCodes] = useState<Record<string, Code[]>>({});
  const [from, setFrom] = useState(() => shiftMonth(seoulToday().slice(0, 7), -(TREND_MONTHS - 1)));
  const [to, setTo] = useState(() => seoulToday().slice(0, 7));
  const [trends, setTrends] = useState<TrendsView | null>(null);
  const [trendsError, setTrendsError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [exporting, setExporting] = useState<'head' | 'trends' | null>(null);
  const [countTab, setCountTab] = useState<CountTab>('부서');

  useEffect(() => {
    let alive = true;
    codeApi.activeCodes([CODE_GROUP.EMPLOYMENT_TYPE, CODE_GROUP.JOB_GRADE, CODE_GROUP.JOB_TITLE])
      .then((c) => { if (alive) setCodes(c); }, () => { if (alive) setCodes({}); });
    return () => { alive = false; };
  }, [codeApi]);

  const headQuery = useMemo<HeadcountQuery>(() => ({
    asOf, deptId, includeSub,
    employmentTypeCode: employmentTypeCode || null, siteCode: siteCode || null,
    gender: gender || null, gradeCode: gradeCode || null, titleCode: titleCode || null,
  }), [asOf, deptId, includeSub, employmentTypeCode, siteCode, gender, gradeCode, titleCode]);

  useEffect(() => {
    let alive = true;
    setHeadError(null);
    api.headcount(headQuery).then(
      (v) => { if (alive) setHead(v); },
      (e: unknown) => { if (alive) { setHead(null); setHeadError(errText(e, '인원현황을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, headQuery]);

  const trendsRangeError = from && to && to < from ? '끝 월이 시작 월보다 앞이에요' : null;
  const trendsQuery = useMemo<TrendsQuery | null>(
    () => (trendsRangeError ? null : { from, to, deptId, includeSub }), [trendsRangeError, from, to, deptId, includeSub]);

  useEffect(() => {
    if (!trendsQuery) return;
    let alive = true;
    setTrendsError(null);
    api.trends(trendsQuery).then(
      (v) => { if (alive) setTrends(v); },
      (e: unknown) => { if (alive) { setTrends(null); setTrendsError(errText(e, '인원 추이를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, trendsQuery]);

  const doExport = async (kind: 'head' | 'trends') => {
    if (exporting) return;
    setExporting(kind); setNotice(null);
    try {
      save(kind === 'head' ? await api.exportHeadcount(headQuery) : await api.exportTrends(trendsQuery!));
    } catch (e) {
      setNotice(errText(e, '내려받지 못했어요'));
    } finally {
      setExporting(null);
    }
  };

  const codeOptions = (group: string) => (codes[group] ?? []).map((c) => ({ value: c.code, label: c.name }));
  return (
    <>
      <PageHead title="인원현황" sub="기준일 인원과 월별 입퇴사 추이를 보세요" />

      <Card i={1}>
        <CardHead
          title="기준일 인원현황"
          sub={head ? `${head.asOf} 기준 · 발령 이력에 맞춰 전보·퇴직이 반영돼요` : '불러오는 중…'}
          right={
            <button type="button" className="btn btn--ghost" onClick={() => void doExport('head')} disabled={!!headError || exporting !== null}>
              <LuDownload /> {exporting === 'head' ? '내려받는 중…' : '엑셀 내려받기'}
            </button>
          }
        />
        <div className="form">
          <div className="form__row">
            <label className="field"><span className="field__label">기준일</span><DateField value={asOf} onChange={setAsOf} aria-label="기준일" /></label>
            <label className="field">
              <span className="field__label">부서</span>
              <select className="input" aria-label="부서" value={deptId ?? ''} onChange={(e) => setDeptId(e.target.value ? Number(e.target.value) : null)}>
                <option value="">전체 부서</option>
                {(head?.deptOptions ?? []).map((d) => <option key={d.deptId} value={d.deptId}>{d.name}</option>)}
              </select>
            </label>
            <label className="check"><input type="checkbox" checked={includeSub} onChange={(e) => setIncludeSub(e.target.checked)} /> 하위 부서 포함</label>
          </div>
          <div className="form__row">
            <label className="field">
              <span className="field__label">고용형태</span>
              <select className="input" aria-label="고용형태" value={employmentTypeCode} onChange={(e) => setEmploymentType(e.target.value)}>
                <option value="">전체</option>
                {codeOptions(CODE_GROUP.EMPLOYMENT_TYPE).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">사업장</span>
              <select className="input" aria-label="사업장" value={siteCode} onChange={(e) => setSiteCode(e.target.value)}>
                <option value="">전체</option>
                {(head?.siteOptions ?? []).map((s) => <option key={s.code} value={s.code}>{s.name}</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">성별</span>
              <select className="input" aria-label="성별" value={gender} onChange={(e) => setGender(e.target.value as '' | 'M' | 'F')}>
                {GENDERS.map((g) => <option key={g.label} value={g.value}>{g.label}</option>)}
              </select>
            </label>
          </div>
          <div className="form__row">
            <label className="field">
              <span className="field__label">직급</span>
              <select className="input" aria-label="직급" value={gradeCode} onChange={(e) => setGradeCode(e.target.value)}>
                <option value="">전체</option>
                {codeOptions(CODE_GROUP.JOB_GRADE).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">직책</span>
              <select className="input" aria-label="직책" value={titleCode} onChange={(e) => setTitleCode(e.target.value)}>
                <option value="">전체</option>
                {codeOptions(CODE_GROUP.JOB_TITLE).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
              </select>
            </label>
          </div>
        </div>
        {headError && <p className="badge badge--red" role="alert">{headError}</p>}
        {notice && <p className="badge badge--red" role="alert">{notice}</p>}
        {head && (
          <div className="section-stack">
            <p className="sm">
              <Badge>{head.asOf} 기준 {head.total}명</Badge>{' '}
              <Badge tone={head.onLeaveCount > 0 ? 'amber' : 'neutral'}>휴직 {head.onLeaveCount}명</Badge>
              <span className="muted"> (퇴직자는 세지 않아요)</span>
            </p>
            <Segmented options={COUNT_TABS} value={countTab} onChange={setCountTab} small scroll label="집계 기준" />
            <div role="tabpanel" aria-label={`${countTab}별 인원`}>
              <CountList title={`${countTab}별`} rows={countRows(head, countTab)} showTitle={false} />
            </div>
          </div>
        )}
      </Card>

      <Card i={2}>
        <CardHead
          title="기간 인원 추이"
          sub={trends ? `${monthText(trends.from)} ~ ${monthText(trends.to)}` : '불러오는 중…'}
          right={
            <button type="button" className="btn btn--ghost" onClick={() => void doExport('trends')} disabled={!!trendsRangeError || !!trendsError || exporting !== null}>
              <LuDownload /> {exporting === 'trends' ? '내려받는 중…' : '엑셀 내려받기'}
            </button>
          }
        />
        <div className="form">
          <div className="form__row">
            <label className="field"><span className="field__label">시작 월</span><MonthField value={from} onChange={setFrom} max={to || undefined} aria-label="시작 월" /></label>
            <label className="field"><span className="field__label">끝 월</span><MonthField value={to} onChange={setTo} min={from || undefined} aria-label="끝 월" /></label>
            <p className="sm muted">부서·하위 포함 조건은 위 기준일 인원현황과 같아요. 최장 24개월까지 볼 수 있어요.</p>
          </div>
        </div>
        {trendsRangeError && <p className="badge badge--red" role="alert">{trendsRangeError}</p>}
        {trendsError && <p className="badge badge--red" role="alert">{trendsError}</p>}
        {trends && (
          <div className="section-stack">
            <p className="sm">
              <Badge>기간 퇴사 {trends.periodRetirements}명</Badge>{' '}
              <Badge>평균 인원 {trends.averageHeadcount.toFixed(1)}명</Badge>{' '}
              <Badge tone="blue">이직률 {trends.turnoverRatePercent.toFixed(1)}%</Badge>
              <span className="muted"> (기간 퇴사자 ÷ 평균 인원)</span>
            </p>
            <TrendChart months={trends.months} />
            <div className="table-wrap">
              <table className="code-table table--fill" aria-label="월별 입퇴사">
                <thead>
                  <tr><th>월</th><th className="num">말 인원</th><th className="num">입사</th><th className="num">퇴사</th><th className="num">순증</th></tr>
                </thead>
                <tbody>
                  {trends.months.map((m) => (
                    <tr key={m.month}>
                      <td data-label="월" className="table__main">{monthText(m.month)}</td>
                      <td data-label="말 인원" className="num">{m.headcount}명</td>
                      <td data-label="입사" className="num">{m.hires}명</td>
                      <td data-label="퇴사" className="num">{m.retirements}명</td>
                      <td data-label="순증" className="num">{m.netChange > 0 ? `+${m.netChange}` : m.netChange}명</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <CountList title="퇴직 사유별" rows={trends.retireReasons} />
          </div>
        )}
      </Card>
    </>
  );
}

function CountList({ title, rows, showTitle = true }: { title: string; rows: readonly (CountRow | DeptCount)[]; showTitle?: boolean }) {
  return (
    <div>
      {showTitle && <p className="sm field__label">{title}</p>}
      {rows.length === 0 ? <p className="sm muted">해당 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--fill" aria-label={title}>
            <tbody>
              {rows.map((r, i) => (
                <tr key={`${r.name}-${i}`}>
                  <td data-label={title} className="table__main">{r.name}</td>
                  <td data-label="인원" className="num">{r.count}명</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

const chartStyle = { width: '100%', height: 'auto', display: 'block' } as const;

/**
 * 월별 추이 차트. 입퇴사(막대)와 말 인원(선)은 규모가 서로 달라 y축을 섞지 않는다 — 차트 두 개로 나눈다.
 * 표가 정답이고 차트는 모양만 본다. 값은 마우스를 올리면 <title>로 나오고 표에도 다 있다.
 */
function TrendChart({ months }: { months: MonthRow[] }) {
  if (months.length === 0) return null;
  const W = 640, H = 150, LEFT = 8, BOTTOM = 22;
  const slot = (W - LEFT * 2) / months.length;
  const barW = Math.max(4, Math.min(14, slot / 3));
  const cx = (i: number) => LEFT + slot * i + slot / 2;
  const monthLabel = (m: MonthRow) => `${monthText(m.month)} 입사 ${m.hires}명 퇴사 ${m.retirements}명 말 인원 ${m.headcount}명`;
  const maxFlow = Math.max(1, ...months.map((m) => Math.max(m.hires, m.retirements)));
  const maxHead = Math.max(1, ...months.map((m) => m.headcount));
  const barH = (v: number) => (v / maxFlow) * (H - BOTTOM - 10);
  const headY = (v: number) => H - BOTTOM - (v / maxHead) * (H - BOTTOM - 10);
  const axis = <line x1={LEFT} x2={W - LEFT} y1={H - BOTTOM} y2={H - BOTTOM} stroke="currentColor" strokeOpacity={0.25} />;
  const monthTicks = months.map((m, i) => (
    <text key={m.month} x={cx(i)} y={H - BOTTOM + 14} textAnchor="middle" fontSize={10} fill="currentColor" opacity={0.7}>
      {Number(m.month.slice(5, 7))}월
    </text>
  ));
  return (
    <div>
      <p className="sm" aria-hidden="true">
        <span style={{ display: 'inline-block', width: 10, height: 10, borderRadius: 2, background: CHART.hires, marginRight: 4 }} />입사
        <span style={{ display: 'inline-block', width: 10, height: 10, borderRadius: 2, background: CHART.retirements, margin: '0 4px 0 12px' }} />퇴사
      </p>
      <svg viewBox={`0 0 ${W} ${H}`} style={chartStyle} role="img" aria-label={`월별 입사·퇴사 막대. ${months.map(monthLabel).join(', ')}`}>
        {axis}
        {months.map((m, i) => (
          <g key={m.month}>
            <rect x={cx(i) - barW - 1} y={H - BOTTOM - barH(m.hires)} width={barW} height={barH(m.hires)} rx={2} fill={CHART.hires}>
              <title>{`${monthText(m.month)} 입사 ${m.hires}명`}</title>
            </rect>
            <rect x={cx(i) + 1} y={H - BOTTOM - barH(m.retirements)} width={barW} height={barH(m.retirements)} rx={2} fill={CHART.retirements}>
              <title>{`${monthText(m.month)} 퇴사 ${m.retirements}명`}</title>
            </rect>
          </g>
        ))}
        {monthTicks}
      </svg>
      <p className="sm" aria-hidden="true" style={{ marginTop: 8 }}>
        <span style={{ display: 'inline-block', width: 14, height: 0, borderTop: `2px solid ${CHART.headcount}`, marginRight: 4, verticalAlign: 'middle' }} />말 인원
      </p>
      <svg viewBox={`0 0 ${W} ${H}`} style={chartStyle} role="img" aria-label={`월별 말 인원 선. ${months.map(monthLabel).join(', ')}`}>
        {axis}
        <polyline points={months.map((m, i) => `${cx(i)},${headY(m.headcount)}`).join(' ')} fill="none" stroke={CHART.headcount} strokeWidth={2} strokeLinejoin="round" />
        {months.map((m, i) => (
          <circle key={m.month} cx={cx(i)} cy={headY(m.headcount)} r={3} fill={CHART.headcount}>
            <title>{`${monthText(m.month)} 말 인원 ${m.headcount}명`}</title>
          </circle>
        ))}
        {monthTicks}
      </svg>
    </div>
  );
}