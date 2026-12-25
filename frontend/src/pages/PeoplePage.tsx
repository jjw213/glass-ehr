import { useCallback, useEffect, useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { LuSearch, LuX, LuPlus, LuRefreshCw, LuEye, LuEyeOff, LuLock, LuIdCard, LuUpload, LuPrinter } from 'react-icons/lu';
import { Actions, Badge, Card, DateField, Modal, MonthField, PageHead, cx, vars } from '../components/ui';
import { codeApi, CODE_GROUP, type CodeApi } from '../api/codes';
import {
  employeeApi, filterEmployees, flattenDepts, seoulToday, statusOf, STATUS_LABEL, validateEmployee, MINUTES_PER_WEEK,
  type Actor, type EmployeeApi, type EmployeeCreate, type EmployeeSummary, type EmployeeView, type EmpStatus, type FlatDept, type StatusFilter,
} from '../api/employees';
import { useCodes } from '../hooks/useCodes';
import { appointmentApi, cancelLabel, type AppointmentApi, type AppointmentView, type Snapshot } from '../api/appointments';
import {
  fetchImportedRecords, httpEmployeeImportApi, httpRecordImportApis,
  type DownloadedFile, type EmployeeImportApi, type ImportApi, type ImportConfirmed, type ImportedRecord, type RecordImportKind,
} from '../api/employeeImport';
import { httpHrCardApi, type HrCardApi } from '../api/hrCards';
import { HrCardPrintDialog } from '../components/HrCardPrint';
import { EmployeeExportButton, EmployeeImportDialog, type ImportWording } from '../components/EmployeeImport';
import { expiryLabel, expiryTone } from '../components/LicenseExpiryWidget';
import { ContractDeliverySection, PendingDeliveriesButton } from '../components/ContractDeliveryAdmin';
import { canScreen, moduleEnabled } from '../nav';
import { canExportEmployees, canRegisterEmployee, canRevealRrn, canViewPersonal, canWriteHrRecord, HIDDEN, shownPersonal, type ViewerRole } from '../lib/privacy';
import {
  hrRecordApi,
  type EducationInput, type EducationView, type FamilyInput, type FamilyView, type HrRecordApi, type LicenseInput, type LicenseView,
} from '../api/hrRecords';
import { useData, useStore } from '../state/store';

/** 인사정보 = 사원 목록 + 인사기록카드 + 신규 등록 (#15). 데이터는 Spring 백엔드 /api/employees·/api/org. */
export function PeoplePage() {
  const { me } = useData();
  const { toast } = useStore();
  const viewer = useMemo<Viewer>(() => ({ id: me.loginId, role: me.role, screens: me.screens, modules: me.modules }), [me.loginId, me.role, me.screens, me.modules]);
  return <EmployeeDirectory api={employeeApi} codes={codeApi} viewer={viewer} toast={toast} />;
}

/** screens = 화면별 동작 권한(#248, 없으면 역할 규칙) */
/** modules: 고객사가 켠 대메뉴(#154). 근태가 꺼지면 근태 요약 탭을 숨긴다(#287). 없으면(데모·이전 서버) 모두 켠 것. */
export interface Viewer extends Actor { role: ViewerRole; screens?: Record<string, string[]>; modules?: readonly string[] }

const STATUS_FILTERS: Array<{ id: StatusFilter; label: string }> = [
  { id: 'ACTIVE', label: '재직' },
  { id: 'PENDING', label: '입사예정' },
  { id: 'RETIRED', label: '퇴직' },
  { id: 'ALL', label: '전체' },
];

const statusTone = (s: EmpStatus) => (s === 'ACTIVE' ? 'green' : s === 'RETIRING' ? 'amber' : s === 'PENDING' ? 'blue' : 'neutral');
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/** 코드값 → 이름. 화면 전체에서 쓰는 코드그룹을 한 번에 불러온다. */
function useNames(api: CodeApi) {
  const grade = useCodes(CODE_GROUP.JOB_GRADE, api);
  const title = useCodes(CODE_GROUP.JOB_TITLE, api);
  const family = useCodes(CODE_GROUP.JOB_FAMILY, api);
  const type = useCodes(CODE_GROUP.EMPLOYMENT_TYPE, api);
  const location = useCodes(CODE_GROUP.WORK_LOCATION, api);
  const reason = useCodes(CODE_GROUP.RETIREMENT_REASON, api);
  const appt = useCodes(CODE_GROUP.APPOINTMENT_TYPE, api);
  return { grade, title, family, type, location, reason, appt };
}
type Names = ReturnType<typeof useNames>;

/** 가족·학력·자격 코드(#292, V094 공통코드 그룹). 세 탭의 입력 양식이 같이 쓴다. */
function useRecordCodes(api: CodeApi) {
  const relation = useCodes(CODE_GROUP.FAMILY_RELATION, api);
  const schoolType = useCodes(CODE_GROUP.SCHOOL_TYPE, api);
  const graduationType = useCodes(CODE_GROUP.GRADUATION_TYPE, api);
  const licenseType = useCodes(CODE_GROUP.LICENSE_TYPE, api);
  return { relation, schoolType, graduationType, licenseType };
}
type RecordCodes = ReturnType<typeof useRecordCodes>;

/** 발령 이력·근로계약 가져오기 창 문구 (#207). 확정 발령·계약으로 등록되며 되돌리면 그 묶음의 것만 지운다. */
const RECORD_WORDING: Record<RecordImportKind, ImportWording> = {
  appointments: {
    title: '발령 이력 가져오기', unit: '건', fileLabel: '발령 이력 파일',
    undoNote: '가져온 발령을 묶음째 지워요. 함께 만든 신규 사원도 지워요. 그 뒤 같은 사원에게 다른 발령이나 데이터가 생겼으면 되돌릴 수 없어요.',
  },
  contracts: {
    title: '근로계약 가져오기', unit: '건', fileLabel: '근로계약 파일',
    undoNote: '가져온 근로계약을 묶음째 지워요.',
  },
};

/** "가져온 기록"의 대상 이름 */
const IMPORT_TARGET_LABEL: Record<string, string> = { EMPLOYEE: '사원 등록', APPOINTMENT: '발령 이력', CONTRACT: '근로계약' };

/** 화면 본문. 스토어 없이 api·viewer·toast 만 받아서 테스트할 수 있다. today 는 Asia/Seoul 'YYYY-MM-DD'. */
export function EmployeeDirectory({ api, codes, viewer, toast, today: todayProp, importApi = httpEmployeeImportApi, appointments = appointmentApi, recordImports = httpRecordImportApis, importedRecords = fetchImportedRecords, hrRecords = hrRecordApi, hrCards = httpHrCardApi, saveHrCard }: {
  api: EmployeeApi; codes: CodeApi; viewer: Viewer; toast: (text: string) => void; today?: string; importApi?: EmployeeImportApi; appointments?: AppointmentApi;
  recordImports?: Record<RecordImportKind, ImportApi>; importedRecords?: (empId: number) => Promise<ImportedRecord[]>; hrRecords?: HrRecordApi;
  hrCards?: HrCardApi; saveHrCard?: (f: DownloadedFile) => void;
}) {
  // 인사기록카드 PDF 출력(#295): 서버 권한 EMP_READ_ALL(관리자·인사·급여)과 같게. 실제 차단은 서버가 한다.
  const canPrintCard = canExportEmployees(viewer.role);
  const [printIds, setPrintIds] = useState<number[] | null>(null);
  const today = todayProp ?? seoulToday();
  const names = useNames(codes);
  // 화면 권한(#248): 신규 등록·가져오기는 인사정보 저장, 가져오기 되돌리기는 삭제. 실제 차단은 서버가 한다.
  const canRegister = canScreen(viewer.screens, 'people', 'WRITE', canRegisterEmployee(viewer.role));
  const canUndoImport = canScreen(viewer.screens, 'people', 'DELETE', canRegisterEmployee(viewer.role));
  const [list, setList] = useState<EmployeeSummary[] | null>(null);
  const [depts, setDepts] = useState<FlatDept[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [q, setQ] = useState('');
  const [deptId, setDeptId] = useState<number | null>(null);
  const [grade, setGrade] = useState('');
  const [status, setStatus] = useState<StatusFilter>('ACTIVE');
  const [sel, setSel] = useState<number | null>(null);
  const [creating, setCreating] = useState(false);
  const canOpenImport = canRegister || canUndoImport;
  const [importing, setImporting] = useState(false);
  const [recordImport, setRecordImport] = useState<RecordImportKind | null>(null);

  useEffect(() => {
    let alive = true;
    Promise.all([api.list(true), api.orgTree(today)]).then(([l, t]) => {
      if (!alive) return;
      setList(l);
      setDepts(flattenDepts(t.roots));
      setLoadError(null);
    }, (e: unknown) => { if (alive) { setList([]); setLoadError(errText(e, '사원 목록을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, today, reload]);

  const deptName = useCallback((id: number | null) => (id === null ? '' : depts.find((d) => d.deptId === id)?.name ?? `부서 ${id}`), [depts]);
  const shown = useMemo(() => filterEmployees(list ?? [], { q, deptId, jobGradeCode: grade, status }, depts, today), [list, q, deptId, grade, status, depts, today]);
  const total = (list ?? []).filter((e) => statusOf(e, today) !== 'RETIRED').length;

  const created = (v: EmployeeView) => {
    setCreating(false);
    setReload((n) => n + 1);
    toast(`${v.name} 님을 사번 ${v.empNo}로 등록했어요`);
    setSel(v.empId);
  };

  const imported = (r: ImportConfirmed) => {
    setImporting(false);
    setReload((n) => n + 1);
    toast(`${r.created}명을 등록했어요`);
  };

  return (
    <>
      {canOpenImport && (
        <EmployeeImportDialog api={importApi} open={importing} onClose={() => setImporting(false)} onDone={imported} canImport={canRegister} canUndo={canUndoImport}
          onUndone={() => { setReload((n) => n + 1); toast('가져오기를 되돌렸어요'); }} />
      )}
      {canOpenImport && recordImport && (
        <EmployeeImportDialog key={recordImport} api={recordImports[recordImport]} wording={RECORD_WORDING[recordImport]} open canImport={canRegister} canUndo={canUndoImport}
          onClose={() => setRecordImport(null)}
          onDone={(r) => { setRecordImport(null); setReload((n) => n + 1); toast(`${r.created}건을 가져왔어요`); }}
          onUndone={() => { setReload((n) => n + 1); toast('가져오기를 되돌렸어요'); }} />
      )}
      <PageHead
        title="인사정보"
        sub={list ? `재직 ${total}명 · 검색 결과 ${shown.length}명` : '불러오는 중…'}
        right={
          <>
            <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
            {canExportEmployees(viewer.role) && <EmployeeExportButton api={importApi} toast={toast} />}
            {canViewPersonal(viewer.role) && <PendingDeliveriesButton />}
            {canPrintCard && (
              <button className="glass pill" onClick={() => setPrintIds(shown.map((e) => e.empId))} disabled={shown.length === 0}>
                <LuPrinter /> 인사기록카드 일괄 출력
              </button>
            )}
            {canOpenImport && (
              <button className="glass pill" onClick={() => setImporting(true)}><LuUpload /> {canRegister ? '엑셀 일괄 등록' : '사원 가져오기 되돌리기'}</button>
            )}
            {canOpenImport && (
              <button className="glass pill" onClick={() => setRecordImport('appointments')}><LuUpload /> {canRegister ? '발령 이력 가져오기' : '발령 이력 가져오기 되돌리기'}</button>
            )}
            {canOpenImport && (
              <button className="glass pill" onClick={() => setRecordImport('contracts')}><LuUpload /> {canRegister ? '근로계약 가져오기' : '근로계약 가져오기 되돌리기'}</button>
            )}
            {canRegister && (
              <button className="btn btn--primary" onClick={() => setCreating(true)}><LuPlus /> 신규 등록</button>
            )}
          </>
        }
      />

      <div className="toolbar rise" style={vars({ i: 1 })}>
        <label className="glass search">
          <LuSearch />
          <input value={q} onChange={(e) => setQ(e.target.value)} placeholder="이름 또는 사번으로 검색" aria-label="이름 또는 사번 검색" />
          {q && <button onClick={() => setQ('')} aria-label="검색어 지우기"><LuX /></button>}
        </label>
        <div className="emp-filters">
          <select className="input" value={deptId ?? ''} onChange={(e) => setDeptId(e.target.value ? Number(e.target.value) : null)} aria-label="부서">
            <option value="">전체 부서</option>
            {depts.map((d) => <option key={d.deptId} value={d.deptId}>{'　'.repeat(d.depth)}{d.name}</option>)}
          </select>
          <select className="input" value={grade} onChange={(e) => setGrade(e.target.value)} aria-label="직급">
            <option value="">전체 직급</option>
            {names.grade.codes.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
        </div>
        <div className="chips" role="radiogroup" aria-label="재직상태">
          {STATUS_FILTERS.map((s) => (
            <button key={s.id} role="radio" aria-checked={status === s.id} className={cx('glass pill', status === s.id && 'active')} onClick={() => setStatus(s.id)}>
              {s.label}
            </button>
          ))}
        </div>
      </div>

      <Card i={2} className="emp-list">
        {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}
        {list === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : shown.length === 0 ? (
          <p className="muted code-empty">검색 결과가 없어요</p>
        ) : (
          <table className="emp-table">
            <thead>
              <tr><th>사번</th><th>성명</th><th>부서</th><th>직급</th><th className="hide-sm">직책</th><th className="hide-sm">고용형태</th><th className="hide-sm">입사일</th><th>상태</th></tr>
            </thead>
            <tbody>
              {shown.map((e) => {
                const st = statusOf(e, today);
                return (
                  <tr key={e.empId} tabIndex={0} onClick={() => setSel(e.empId)} onKeyDown={(k) => { if (k.key === 'Enter' || k.key === ' ') { k.preventDefault(); setSel(e.empId); } }} aria-label={`${e.name} 인사기록카드 열기`}>
                    <td className="emp-table__no"><code>{e.empNo}</code></td>
                    <td className="emp-table__name"><strong>{e.name}</strong></td>
                    <td className="emp-table__dept">{deptName(e.currentDeptId)}</td>
                    <td className="emp-table__grade">{names.grade.nameOf(e.jobGradeCode)}</td>
                    <td className="hide-sm">{names.title.nameOf(e.jobTitleCode)}</td>
                    <td className="hide-sm">{names.type.nameOf(e.employmentTypeCode)}</td>
                    <td className="hide-sm num">{e.hireDate}</td>
                    <td className="emp-table__status"><Badge tone={statusTone(st)}>{STATUS_LABEL[st]}</Badge></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </Card>

      {sel !== null && (
        <EmployeeCard key={sel} api={api} appointments={appointments} importedRecords={importedRecords} hrRecords={hrRecords} codes={codes} empId={sel} viewer={viewer} names={names} deptName={deptName} today={today} onClose={() => setSel(null)}
          onPrint={canPrintCard ? () => setPrintIds([sel]) : undefined} />
      )}
      {printIds && (
        <HrCardPrintDialog api={hrCards} empIds={printIds} canRevealRrn={canRevealRrn(viewer.role)} open onClose={() => setPrintIds(null)} toast={toast}
          {...(saveHrCard ? { save: saveHrCard } : {})} />
      )}

      <Modal open={creating} onClose={() => setCreating(false)} title="신규 사원 등록">
        {creating && <EmployeeCreateForm api={api} viewer={viewer} names={names} depts={depts} today={today} onCreated={created} onCancel={() => setCreating(false)} />}
      </Modal>
    </>
  );
}

/* ---------------- 인사기록카드 ---------------- */

const TABS = ['인적사항', '가족', '학력', '자격', '발령 이력', '근로계약', '근태 요약', '가져온 기록'] as const;
type Tab = typeof TABS[number];

/** 원문을 화면에 띄워 두는 시간(ms). 지나면 다시 가린다. */
const RRN_SHOW_MS = 30_000;

const hm = (m: number | null) => (m === null ? '' : `${Math.floor(m / 60)}시간${m % 60 ? ` ${m % 60}분` : ''}`);

function EmployeeCard({ api, appointments, importedRecords, hrRecords, codes, empId, viewer, names, deptName, today, onClose, onPrint }: {
  api: EmployeeApi; appointments: AppointmentApi; importedRecords: (empId: number) => Promise<ImportedRecord[]>; hrRecords: HrRecordApi; codes: CodeApi; empId: number; viewer: Viewer; names: Names; deptName: (id: number | null) => string; today: string; onClose: () => void;
  onPrint?: () => void;
}) {
  const recCodes = useRecordCodes(codes);
  const canWrite = canWriteHrRecord(viewer.role);
  const [emp, setEmp] = useState<EmployeeView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<Tab>('인적사항');
  const [rrnPlain, setRrnPlain] = useState<string | null>(null);
  const [rrnError, setRrnError] = useState<string | null>(null);
  const [revealing, setRevealing] = useState(false);

  useEffect(() => {
    let alive = true;
    api.get(empId).then((v) => { if (alive) setEmp(v); }, (e: unknown) => { if (alive) setError(errText(e, '인사기록카드를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, empId]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  // 원문은 잠깐만 보이고 다시 가린다
  useEffect(() => {
    if (rrnPlain === null) return;
    const t = setTimeout(() => setRrnPlain(null), RRN_SHOW_MS);
    return () => clearTimeout(t);
  }, [rrnPlain]);

  const reveal = async () => {
    setRevealing(true);
    setRrnError(null);
    try { setRrnPlain(await api.revealRrn(empId, 'VIEW', viewer)); } catch (e) { setRrnError(errText(e, '원문을 불러오지 못했어요')); } finally { setRevealing(false); }
  };

  const personal = canViewPersonal(viewer.role);
  const st = emp ? statusOf(emp, today) : null;

  return (
    <div className="drawer" onClick={onClose}>
      <aside className="glass drawer__panel emp-card" onClick={(e) => e.stopPropagation()} role="dialog" aria-modal="true" aria-label={emp ? `${emp.name} 인사기록카드` : '인사기록카드'}>
        <div className="modal__grab" />
        <button className="iconbtn drawer__close" onClick={onClose} aria-label="닫기"><LuX /></button>
        {error ? (
          <p className="badge badge--red" role="alert">{error}</p>
        ) : !emp ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : (
          <>
            <header className="emp-card__head">
              <span className="emp-card__mark" aria-hidden><LuIdCard /></span>
              <div>
                <h2>{emp.name}</h2>
                <p className="muted sm"><code>{emp.empNo}</code> · {deptName(emp.currentDeptId)} · {names.grade.nameOf(emp.jobGradeCode)}{emp.jobTitleCode ? ` · ${names.title.nameOf(emp.jobTitleCode)}` : ''}</p>
              </div>
              {st && <Badge tone={statusTone(st)}>{STATUS_LABEL[st]}</Badge>}
            </header>
            {onPrint && (
              <Actions primary={<button type="button" className="glass pill" onClick={onPrint}><LuPrinter /> PDF 출력</button>} />
            )}

            <div className="emp-tabs" role="tablist" aria-label="인사기록카드 항목">
              {TABS.filter((t) => t !== '근태 요약' || moduleEnabled('attendance', viewer.modules)).map((t) => (
                <button key={t} role="tab" aria-selected={tab === t} className={cx(tab === t && 'on')} onClick={() => setTab(t)}>{t}</button>
              ))}
            </div>

            <div role="tabpanel" aria-label={tab} className="emp-panel">
              {tab === '인적사항' && <PersonalTab emp={emp} viewer={viewer} names={names} rrnPlain={rrnPlain} rrnError={rrnError} revealing={revealing} onReveal={() => void reveal()} onHide={() => setRrnPlain(null)} />}
              {tab === '가족' && <FamilyTab empId={emp.empId} hrRecords={hrRecords} codes={recCodes} canWrite={canWrite} />}
              {tab === '학력' && <EducationTab empId={emp.empId} hrRecords={hrRecords} codes={recCodes} canWrite={canWrite} />}
              {tab === '자격' && <LicenseTab empId={emp.empId} hrRecords={hrRecords} codes={recCodes} canWrite={canWrite} today={today} />}
              {tab === '발령 이력' && <AssignmentTab emp={emp} names={names} deptName={deptName} appointments={appointments} />}
              {tab === '근로계약' && (personal ? <ContractTab emp={emp} names={names} canWrite={canWrite} /> : <Locked />)}
              {tab === '근태 요약' && (personal ? <AttendanceTab /> : <Locked />)}
              {tab === '가져온 기록' && (personal ? <ImportedTab empId={emp.empId} load={importedRecords} /> : <Locked />)}
            </div>
          </>
        )}
      </aside>
    </div>
  );
}

function Locked() {
  return <p className="emp-locked muted"><LuLock /> 인사·급여 담당자만 볼 수 있어요</p>;
}

function Rows({ rows }: { rows: Array<[string, ReactNode]> }) {
  return (
    <dl className="emp-rows">
      {rows.map(([k, v]) => (
        <div key={k}><dt>{k}</dt><dd>{v === '' || v === null || v === undefined ? <span className="muted">-</span> : v}</dd></div>
      ))}
    </dl>
  );
}

function PersonalTab({ emp, viewer, names, rrnPlain, rrnError, revealing, onReveal, onHide }: {
  emp: EmployeeView; viewer: Viewer; names: Names; rrnPlain: string | null; rrnError: string | null; revealing: boolean; onReveal: () => void; onHide: () => void;
}) {
  const p = shownPersonal(viewer.role, emp);
  const rrnCell = (
    <span className="emp-rrn">
      <code data-testid="rrn">{rrnPlain ?? p.rrn}</code>
      {canRevealRrn(viewer.role) && emp.rrnMasked && (
        rrnPlain === null
          ? <button type="button" className="link" onClick={onReveal} disabled={revealing}><LuEye /> 원문 보기</button>
          : <button type="button" className="link" onClick={onHide}><LuEyeOff /> 가리기</button>
      )}
    </span>
  );
  return (
    <>
      <Rows rows={[
        ['사번', <code key="no">{emp.empNo}</code>],
        ['성명', emp.name],
        ['성별', emp.gender === 'M' ? '남' : '여'],
        ['생년월일', p.birthDate],
        ['주민등록번호', rrnCell],
        ['주소', p.address],
        ['회사 이메일', emp.workEmail ?? ''],
        ['이력', p.careerHistory],
        ['종사 업무', canViewPersonal(viewer.role) ? emp.jobDescription : HIDDEN],
        ['직군', names.family.nameOf(emp.jobFamilyCode)],
        ['사업장', emp.siteCode],
        ['근무지', names.location.nameOf(emp.workLocationCode)],
        ['기타', canViewPersonal(viewer.role) ? emp.otherNote ?? '' : HIDDEN],
      ]} />
      {rrnPlain !== null && <p className="muted sm emp-note">원문 조회 기록이 남았어요. 30초 뒤 다시 가려져요.</p>}
      {rrnError && <p className="badge badge--red" role="alert">{rrnError}</p>}
    </>
  );
}

interface TimelineRow { key: string; date: string; kind: string; tone: 'blue' | 'amber' | 'neutral'; detail: string; state?: string }

/**
 * 발령 이력 탭(#60). 서버 발령 이력(GET /employees/{id}/appointments)을 발령일 역순으로 보인다.
 * 일반 사원은 서버가 본인 것·확정분만 준다(다른 사람 것은 403). 발령 기능 전에 등록된 사원은 입사·퇴직 발령이 없을 수 있어
 * 그때는 근로자 명부의 입사일·퇴직일로 그 줄을 채운다.
 */
function AssignmentTab({ emp, names, deptName, appointments }: { emp: EmployeeView; names: Names; deptName: (id: number | null) => string; appointments: AppointmentApi }) {
  const [list, setList] = useState<AppointmentView[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    appointments.byEmployee(emp.empId).then((l) => { if (alive) setList(l); }, (e: unknown) => { if (alive) { setList([]); setError(errText(e, '발령 이력을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [appointments, emp.empId]);

  const describe = (s: Snapshot) => [deptName(s.deptId), names.grade.nameOf(s.jobGradeCode), names.title.nameOf(s.jobTitleCode)].filter(Boolean).join(' · ');
  // 발령코드는 관리자가 더할 수 있어 처리방식(#142)으로 판단한다. 사용 안 함 코드는 목록에 없어 코드값으로 대신한다(시드 코드는 처리방식과 같은 이름)
  const sysOf = (code: string) => names.appt.codes.find((c) => c.code === code)?.sysType ?? code;
  const rows: TimelineRow[] = (list ?? []).map((a) => ({
    key: `a${a.apptId}`, date: a.effectiveDate,
    kind: `${names.appt.nameOf(a.apptTypeCode)}${a.cancelOfApptId !== null ? ' 취소' : ''}`,
    tone: a.cancelOfApptId !== null || sysOf(a.apptTypeCode) === 'RETIREMENT' ? 'amber' : 'blue',
    // 과거 휴직 코드가 사용 중지되어 활성 코드 목록에서 빠져도 발령에 저장된 휴직 기간은 유지한다.
    detail: [a.leaveStartDate ? `${a.leaveStartDate} ~ ${a.leaveEndDate ?? ''}` : describe(a.after), a.reason].filter(Boolean).join(' · '),
    state: a.cancelledByApptId !== null ? cancelLabel(list ?? [], a.cancelledByApptId) : a.confirmed ? undefined : '미확정',
  }));
  if (list !== null && !list.some((a) => sysOf(a.apptTypeCode) === 'HIRE')) {
    rows.push({ key: 'hire', date: emp.hireDate, kind: '입사', tone: 'blue', detail: [deptName(emp.currentDeptId), names.grade.nameOf(emp.jobGradeCode), names.title.nameOf(emp.jobTitleCode)].filter(Boolean).join(' · ') });
  }
  if (list !== null && emp.retireDate && !list.some((a) => sysOf(a.apptTypeCode) === 'RETIREMENT' && a.confirmed && a.cancelledByApptId === null)) {
    rows.push({ key: 'retire', date: emp.retireDate, kind: '퇴직', tone: 'amber', detail: names.reason.nameOf(emp.retireReasonCode) });
  }
  // 발령일 역순, 같은 날은 나중에 등록된 것이 위
  const shown = rows.map((r, i) => ({ r, i })).sort((x, y) => (x.r.date < y.r.date ? 1 : x.r.date > y.r.date ? -1 : y.i - x.i)).map((x) => x.r);
  return (
    <>
      {error && <p className="badge badge--amber" role="alert">{error}</p>}
      {list === null ? <p className="muted code-empty">불러오는 중…</p> : (
        <ol className="emp-timeline">
          {shown.map((r) => (
            <li key={r.key}><span className="num">{r.date}</span><Badge tone={r.tone}>{r.kind}</Badge><span>{r.detail}{r.state && <> <Badge tone="neutral">{r.state}</Badge></>}</span></li>
          ))}
        </ol>
      )}
      <p className="muted sm emp-note">발령 이력은 인사발령에서 확정한 것부터 반영돼요. 부서명은 오늘 기준 조직명이에요.</p>
    </>
  );
}

function ContractTab({ emp, names, canWrite }: { emp: EmployeeView; names: Names; canWrite: boolean }) {
  const period = emp.contractStartDate || emp.contractEndDate ? `${emp.contractStartDate ?? ''} ~ ${emp.contractEndDate ?? ''}` : '기간의 정함 없음';
  return (
    <div className="section-stack">
    <Rows rows={[
      ['고용형태', names.type.nameOf(emp.employmentTypeCode)],
      ['입사일', emp.hireDate],
      ['고용갱신일', emp.renewalDate ?? ''],
      ['계약기간', period],
      ['1주 소정근로시간', hm(emp.weeklyContractMinutes)],
      ['근무지', names.location.nameOf(emp.workLocationCode)],
      ['고용 관련 메모', emp.employmentNote ?? ''],
      ['퇴직일', emp.retireDate ?? ''],
      ['퇴직 사유', emp.retireReasonCode ? [names.reason.nameOf(emp.retireReasonCode), emp.retireReasonDetail].filter(Boolean).join(' · ') : ''],
      ['명부 보존기한', emp.recordRetentionUntil ?? ''],
    ]} />
    {/* #296 근로계약서 전자 교부·직원 확인 기록 */}
    <ContractDeliverySection empId={emp.empId} canWrite={canWrite} />
    </div>
  );
}

/** 데이터 가져오기로 옮긴 이 사원의 기록 (#207). 서버가 현재 법인·되돌리지 않은 묶음만 준다. */
function ImportedTab({ empId, load }: { empId: number; load: (empId: number) => Promise<ImportedRecord[]> }) {
  const [list, setList] = useState<ImportedRecord[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    load(empId).then((l) => { if (alive) setList(l); }, (e: unknown) => { if (alive) { setList([]); setError(errText(e, '가져온 기록을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [load, empId]);

  if (error) return <p className="badge badge--amber" role="alert">{error}</p>;
  if (list === null) return <p className="muted code-empty">불러오는 중…</p>;
  if (list.length === 0) return <p className="muted code-empty">데이터 가져오기로 옮긴 기록이 없어요.</p>;
  return (
    <>
      <div className="table-wrap">
        <table className="code-table table--cards import-table">
          <thead><tr><th>대상</th><th>기록</th><th>파일</th><th>가져온 때</th></tr></thead>
          <tbody>
            {list.map((r) => (
              <tr key={`${r.target}-${r.batchId}-${r.refId}`}>
                <td><Badge tone="blue">{IMPORT_TARGET_LABEL[r.target] ?? r.target}</Badge></td>
                <td className="table__main">{r.refLabel}</td>
                <td data-label="파일">{r.fileName ?? ''} <span className="muted">({r.batchId}번)</span></td>
                <td data-label="가져온 때">{r.createdAt.slice(0, 16).replace('T', ' ')} · {r.createdBy}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="muted sm emp-note">되돌린 가져오기 묶음의 기록은 보이지 않아요.</p>
    </>
  );
}

/* ---- 가족·학력·자격 (#292) ---- */

interface RecCol<T> { key: string; label: string; cell: (r: T) => ReactNode }

/** 양식은 빈 칸을 '' 로 두고 저장할 때 null 로 바꾼다(백엔드 HrRecordDtos 는 null 을 받는다). */
type FamilyDraft = Omit<FamilyInput, 'birthDate' | 'note'> & { birthDate: string; note: string };
type EducationDraft = Omit<EducationInput, 'major' | 'enterYm' | 'gradYm' | 'graduateTypeCode' | 'note'>
  & { major: string; enterYm: string; gradYm: string; graduateTypeCode: string; note: string };
type LicenseDraft = Omit<LicenseInput, 'issuer' | 'acquiredDate' | 'expiryDate' | 'licenseNo'> & { issuer: string; acquiredDate: string; expiryDate: string; licenseNo: string };

/**
 * 가족·학력·자격 탭의 공통 틀(#292). 목록을 읽고, 쓰기 권한이 있으면 추가·수정·삭제 버튼을 단다.
 * 권한 판정은 서버가 기준이고 여기서는 버튼만 숨긴다(권한 없으면 서버가 403). 세 탭이 목록·저장·삭제 확인을 다시 쓰지 않게 모았다.
 */
function RecordPanel<T extends { empId: number }, I>({
  empId, kind, canWrite, load, create, update, remove, idOf, cols, empty, initialDraft, toDraft, validate, renderForm,
}: {
  empId: number; kind: string; canWrite: boolean;
  load: (empId: number) => Promise<T[]>; create: (empId: number, input: I) => Promise<T>;
  update: (id: number, input: I) => Promise<T>; remove: (id: number) => Promise<void>;
  idOf: (r: T) => number; cols: Array<RecCol<T>>; empty: string;
  /** 추가 양식의 처음 값. toDraft 는 저장된 한 건을 양식으로 되돌린다. */
  initialDraft: I; toDraft: (r: T) => I;
  validate: (d: I) => string | null;
  renderForm: (f: { draft: I; patch: (p: Partial<I>) => void; submit: () => void; saving: boolean; error: string | null; cancel: () => void }) => ReactNode;
}) {
  const [rows, setRows] = useState<T[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [formOpen, setFormOpen] = useState(false);
  const [editId, setEditId] = useState<number | null>(null);
  const [draft, setDraft] = useState<I | null>(null);
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    load(empId).then((l) => { if (alive) setRows(l); },
      (e: unknown) => { if (alive) { setRows([]); setError(errText(e, `${kind} 목록을 불러오지 못했어요`)); } });
    return () => { alive = false; };
  }, [load, empId, kind]);

  const patch = (p: Partial<I>) => setDraft((d) => (d === null ? d : { ...d, ...p }));
  const cancel = () => { setFormOpen(false); setDraft(null); setFormError(null); };
  const open = (r: T | null) => {
    setEditId(r === null ? null : idOf(r));
    setDraft(r === null ? initialDraft : toDraft(r));
    setFormError(null);
    setFormOpen(true);
  };

  const submit = async () => {
    if (draft === null) return;
    const msg = validate(draft);
    if (msg) { setFormError(msg); return; }
    setSaving(true); setFormError(null);
    try {
      if (editId === null) await create(empId, draft); else await update(editId, draft);
      setRows(await load(empId));
      cancel();
    } catch (e) { setFormError(errText(e, `${kind}을(를) 저장하지 못했어요`)); } finally { setSaving(false); }
  };

  const del = async (r: T) => {
    if (!window.confirm(`${kind} 기록을 지울까요? 되돌릴 수 없어요`)) return;
    try {
      await remove(idOf(r));
      setRows(await load(empId));
    } catch (e) { setError(errText(e, `${kind}을(를) 지우지 못했어요`)); }
  };

  if (error) return <p className="badge badge--amber" role="alert">{error}</p>;
  if (rows === null) return <p className="muted code-empty">불러오는 중…</p>;
  return (
    <>
      {canWrite && !formOpen && <Actions primary={<button type="button" className="btn btn--primary" onClick={() => open(null)}><LuPlus /> {kind} 추가</button>} />}
      {rows.length === 0 ? (
        <p className="muted code-empty">{empty}</p>
      ) : (
        <div className="table-wrap">
          <table className="code-table table--cards">
            <thead><tr>{cols.map((c) => <th key={c.key}>{c.label}</th>)}{canWrite && <th aria-label="관리" />}</tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={idOf(r)}>
                  {cols.map((c, i) => (i === 0
                    ? <td key={c.key} className="table__main"><strong>{c.cell(r)}</strong></td>
                    : <td key={c.key} data-label={c.label}>{c.cell(r)}</td>))}
                  {canWrite && (
                    <td className="btn-row code-table__actions">
                      <button type="button" className="link" onClick={() => open(r)}>수정</button>
                      <button type="button" className="link" onClick={() => void del(r)}>삭제</button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {formOpen && draft !== null && renderForm({
        draft, patch, submit: () => void submit(), saving, error: formError, cancel,
      })}
    </>
  );
}

/** 저장할 때 '' 을 null 로 바꾼다(백엔드 검증과 같은 자리). */
const blankToNull = (s: string) => s.trim() === '' ? null : s.trim();

/** 한 줄 입력 칸. maxLength 는 백엔드 @Size 값과 같은 자리에서 막는다. */
function TextField({ label, value, onChange, max, type = 'text', picker, hint }: {
  label: string; value: string; onChange: (v: string) => void; max?: number; type?: string; hint?: string;
  /** 날짜·월 칸은 브라우저 기본 입력 대신 선택 부품(#261) */
  picker?: 'date' | 'month';
}) {
  return (
    <label className="field">
      <span className="field__label">{label}</span>
      {picker === 'date' ? <DateField value={value} onChange={onChange} />
        : picker === 'month' ? <MonthField value={value} onChange={onChange} />
        : <input className="input" type={type} maxLength={max} autoComplete="off" value={value} onChange={(e) => onChange(e.target.value)} />}
      {hint && <span className="muted sm">{hint}</span>}
    </label>
  );
}

/** 공통코드 고르기 칸. 코드는 관리자가 코드 관리에서 더한다(#292). */
function PickField({ label, value, onChange, options, emptyLabel = '선택' }: {
  label: string; value: string; onChange: (v: string) => void; options: Array<{ value: string; label: string }>; emptyLabel?: string;
}) {
  return (
    <label className="field">
      <span className="field__label">{label}</span>
      <select className="input" value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">{emptyLabel}</option>
        {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
      </select>
    </label>
  );
}

/** yes/no 고르기 칸. */
function YesNoField({ label, value, onChange, yes, no }: { label: string; value: boolean; onChange: (v: boolean) => void; yes: string; no: string }) {
  return (
    <label className="field">
      <span className="field__label">{label}</span>
      <select className="input" value={value ? 'y' : 'n'} onChange={(e) => onChange(e.target.value === 'y')}>
        <option value="n">{no}</option><option value="y">{yes}</option>
      </select>
    </label>
  );
}

/** 두 날짜('YYYY-MM-DD')의 차이. 날짜만 있어도 시각대 기준이 흐트러지지 않게 UTC 로 붙인다. */
const daysBetween = (from: string, to: string) =>
  Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86400000);

const FAMILY_BLANK: FamilyDraft = { relationCode: '', name: '', birthDate: '', live: false, support: false, note: '' };

function FamilyTab({ empId, hrRecords, codes, canWrite }: { empId: number; hrRecords: HrRecordApi; codes: RecordCodes; canWrite: boolean }) {
  const toInput = (d: FamilyDraft): FamilyInput => ({
    relationCode: d.relationCode, name: d.name.trim(), birthDate: blankToNull(d.birthDate), live: d.live, support: d.support, note: blankToNull(d.note),
  });
  return (
    <RecordPanel<FamilyView, FamilyDraft>
      empId={empId} kind="가족" canWrite={canWrite}
      load={hrRecords.listFamily} create={(e, d) => hrRecords.createFamily(e, toInput(d))}
      update={(id, d) => hrRecords.updateFamily(id, toInput(d))} remove={hrRecords.removeFamily}
      idOf={(r) => r.familyId} empty="등록한 가족이 없어요."
      initialDraft={FAMILY_BLANK} toDraft={(r) => ({ ...r, birthDate: r.birthDate ?? '', note: r.note ?? '' })}
      validate={(d) => (d.relationCode === '' ? '관계 코드는 비울 수 없어요' : d.name.trim() === '' ? '이름은 비울 수 없어요' : null)}
      cols={[
        { key: 'rel', label: '관계', cell: (r) => r.relationName ?? r.relationCode },
        { key: 'name', label: '이름', cell: (r) => r.name },
        { key: 'birth', label: '생년월일', cell: (r) => r.birthDate ?? '' },
        { key: 'live', label: '동거', cell: (r) => <Badge tone={r.live ? 'green' : 'neutral'}>{r.live ? '동거' : '별도'}</Badge> },
        { key: 'support', label: '부양', cell: (r) => <Badge tone={r.support ? 'blue' : 'neutral'}>{r.support ? '부양' : '미부양'}</Badge> },
        { key: 'note', label: '비고', cell: (r) => r.note ?? '' },
      ]}
      renderForm={({ draft: d, patch, submit, saving, error, cancel }) => (
        <form className="form emp-form" onSubmit={(e) => { e.preventDefault(); submit(); }}>
          <p className="muted sm">가족 기록에는 주민등록번호를 받지 않아요(#292). 관계 코드는 코드 관리에서 더합니다.</p>
          <div className="form__row">
            <PickField label="관계" value={d.relationCode} onChange={(v) => patch({ relationCode: v })}
              options={codes.relation.codes.map((c) => ({ value: c.code, label: c.name }))} />
            <TextField label="이름" value={d.name} max={50} onChange={(v) => patch({ name: v })} />
          </div>
          <div className="form__row">
            <TextField label="생년월일" picker="date" value={d.birthDate} onChange={(v) => patch({ birthDate: v })} />
            <YesNoField label="동거 여부" value={d.live} onChange={(v) => patch({ live: v })} yes="동거" no="별도" />
            <YesNoField label="부양 여부" value={d.support} onChange={(v) => patch({ support: v })} yes="부양" no="미부양" />
          </div>
          <TextField label="비고" value={d.note} max={500} onChange={(v) => patch({ note: v })} />
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={cancel}>취소</button>
            <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
          </div>
        </form>
      )}
    />
  );
}

const EDUCATION_BLANK: EducationDraft = { schoolTypeCode: '', schoolName: '', major: '', enterYm: '', gradYm: '', graduateTypeCode: '', note: '' };

function EducationTab({ empId, hrRecords, codes, canWrite }: { empId: number; hrRecords: HrRecordApi; codes: RecordCodes; canWrite: boolean }) {
  /** enterYm·gradYm 은 그 달 1일 날짜로 보낸다(백엔드 EducationInput). */
  const ymToDate = (ym: string) => (ym === '' ? null : `${ym}-01`);
  const dateToYm = (d: string | null) => d?.slice(0, 7) ?? '';
  const toInput = (d: EducationDraft): EducationInput => ({
    schoolTypeCode: d.schoolTypeCode, schoolName: d.schoolName.trim(), major: blankToNull(d.major),
    enterYm: ymToDate(d.enterYm), gradYm: ymToDate(d.gradYm), graduateTypeCode: blankToNull(d.graduateTypeCode), note: blankToNull(d.note),
  });
  return (
    <RecordPanel<EducationView, EducationDraft>
      empId={empId} kind="학력" canWrite={canWrite}
      load={hrRecords.listEducation} create={(e, d) => hrRecords.createEducation(e, toInput(d))}
      update={(id, d) => hrRecords.updateEducation(id, toInput(d))} remove={hrRecords.removeEducation}
      idOf={(r) => r.educationId} empty="등록한 학력이 없어요."
      initialDraft={EDUCATION_BLANK}
      toDraft={(r) => ({
        schoolTypeCode: r.schoolTypeCode, schoolName: r.schoolName, major: r.major ?? '',
        enterYm: dateToYm(r.enterYm), gradYm: dateToYm(r.gradYm), graduateTypeCode: r.graduateTypeCode ?? '', note: r.note ?? '',
      })}
      validate={(d) => (d.schoolTypeCode === '' ? '학교 종류 코드는 비울 수 없어요'
        : d.schoolName.trim() === '' ? '학교명은 비울 수 없어요'
          : d.enterYm !== '' && d.gradYm !== '' && d.gradYm < d.enterYm ? '졸업 연월이 입학 연월보다 빠를 수 없어요' : null)}
      cols={[
        { key: 'type', label: '학교 구분', cell: (r) => r.schoolTypeName ?? r.schoolTypeCode },
        { key: 'name', label: '학교명', cell: (r) => r.schoolName },
        { key: 'major', label: '전공', cell: (r) => r.major ?? '' },
        { key: 'period', label: '재학 기간', cell: (r) => `${r.enterYm?.slice(0, 7) ?? ''} ~ ${r.gradYm?.slice(0, 7) ?? ''}` },
        { key: 'grad', label: '졸업 구분', cell: (r) => r.graduateTypeName ?? r.graduateTypeCode ?? '' },
      ]}
      renderForm={({ draft: d, patch, submit, saving, error, cancel }) => (
        <form className="form emp-form" onSubmit={(e) => { e.preventDefault(); submit(); }}>
          <div className="form__row">
            <PickField label="학교 종류" value={d.schoolTypeCode} onChange={(v) => patch({ schoolTypeCode: v })}
              options={codes.schoolType.codes.map((c) => ({ value: c.code, label: c.name }))} />
            <TextField label="학교명" value={d.schoolName} max={100} onChange={(v) => patch({ schoolName: v })} />
          </div>
          <div className="form__row">
            <TextField label="전공" value={d.major} max={100} onChange={(v) => patch({ major: v })} />
            <TextField label="입학 연월" picker="month" value={d.enterYm} onChange={(v) => patch({ enterYm: v })} />
            <TextField label="졸업 연월" picker="month" value={d.gradYm} onChange={(v) => patch({ gradYm: v })} />
          </div>
          <div className="form__row">
            <PickField label="졸업 구분" value={d.graduateTypeCode} onChange={(v) => patch({ graduateTypeCode: v })}
              options={codes.graduationType.codes.map((c) => ({ value: c.code, label: c.name }))} />
            <TextField label="비고" value={d.note} max={500} onChange={(v) => patch({ note: v })} />
          </div>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={cancel}>취소</button>
            <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
          </div>
        </form>
      )}
    />
  );
}

const LICENSE_BLANK: LicenseDraft = { licenseTypeCode: '', licenseName: '', issuer: '', acquiredDate: '', expiryDate: '', licenseNo: '' };

function LicenseTab({ empId, hrRecords, codes, canWrite, today }: {
  empId: number; hrRecords: HrRecordApi; codes: RecordCodes; canWrite: boolean; today: string;
}) {
  const toInput = (d: LicenseDraft): LicenseInput => ({
    licenseTypeCode: d.licenseTypeCode, licenseName: d.licenseName.trim(), issuer: blankToNull(d.issuer),
    acquiredDate: blankToNull(d.acquiredDate), expiryDate: blankToNull(d.expiryDate), licenseNo: blankToNull(d.licenseNo),
  });
  return (
    <RecordPanel<LicenseView, LicenseDraft>
      empId={empId} kind="자격" canWrite={canWrite}
      load={hrRecords.listLicense} create={(e, d) => hrRecords.createLicense(e, toInput(d))}
      update={(id, d) => hrRecords.updateLicense(id, toInput(d))} remove={hrRecords.removeLicense}
      idOf={(r) => r.licenseId} empty="등록한 자격이 없어요."
      initialDraft={LICENSE_BLANK}
      toDraft={(r) => ({
        licenseTypeCode: r.licenseTypeCode, licenseName: r.licenseName, issuer: r.issuer ?? '',
        acquiredDate: r.acquiredDate ?? '', expiryDate: r.expiryDate ?? '', licenseNo: r.licenseNo ?? '',
      })}
      validate={(d) => (d.licenseTypeCode === '' ? '자격 종류 코드는 비울 수 없어요'
        : d.licenseName.trim() === '' ? '자격명은 비울 수 없어요'
          : d.acquiredDate !== '' && d.expiryDate !== '' && d.expiryDate < d.acquiredDate ? '만료일이 취득일보다 빠를 수 없어요' : null)}
      cols={[
        { key: 'type', label: '자격 종류', cell: (r) => r.licenseTypeName ?? r.licenseTypeCode },
        { key: 'name', label: '자격명', cell: (r) => r.licenseName },
        { key: 'issuer', label: '발급기관', cell: (r) => r.issuer ?? '' },
        { key: 'acquired', label: '취득일', cell: (r) => r.acquiredDate ?? '' },
        {
          key: 'expiry', label: '만료일', cell: (r) => {
            if (r.expiryDate === null) return '';
            const left = daysBetween(today, r.expiryDate);
            return <Badge tone={expiryTone(left)}>{r.expiryDate} {expiryLabel(left)}</Badge>;
          },
        },
        { key: 'no', label: '자격증 번호', cell: (r) => r.licenseNo ?? '' },
      ]}
      renderForm={({ draft: d, patch, submit, saving, error, cancel }) => (
        <form className="form emp-form" onSubmit={(e) => { e.preventDefault(); submit(); }}>
          <div className="form__row">
            <PickField label="자격 종류" value={d.licenseTypeCode} onChange={(v) => patch({ licenseTypeCode: v })}
              options={codes.licenseType.codes.map((c) => ({ value: c.code, label: c.name }))} />
            <TextField label="자격명" value={d.licenseName} max={100} onChange={(v) => patch({ licenseName: v })} />
          </div>
          <div className="form__row">
            <TextField label="발급기관" value={d.issuer} max={100} onChange={(v) => patch({ issuer: v })} />
            <TextField label="취득일" picker="date" value={d.acquiredDate} onChange={(v) => patch({ acquiredDate: v })} />
            <TextField label="만료일" picker="date" value={d.expiryDate} onChange={(v) => patch({ expiryDate: v })} />
          </div>
          <TextField label="자격증 번호" value={d.licenseNo} max={50} onChange={(v) => patch({ licenseNo: v })} />
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={cancel}>취소</button>
            <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
          </div>
        </form>
      )}
    />
  );
}

function AttendanceTab() {
  return <p className="emp-locked muted">근태 모듈이 만들어지면 이번 달 근무시간·연장근로·연차 사용 현황을 여기에서 보여 줘요.</p>;
}

/* ---------------- 신규 등록 ---------------- */

interface Draft {
  siteCode: string; name: string; gender: '' | 'M' | 'F'; birthDate: string; address: string; careerHistory: string;
  jobDescription: string; jobFamilyCode: string; hireDate: string; contractStartDate: string; contractEndDate: string;
  employmentTypeCode: string; weeklyHours: string; weeklyMinutes: string; workLocationCode: string; employmentNote: string;
  deptId: string; jobGradeCode: string; jobTitleCode: string; rrn: string; workEmail: string;
}

const emptyDraft = (today: string): Draft => ({
  siteCode: 'S01', name: '', gender: '', birthDate: '', address: '', careerHistory: '', jobDescription: '', jobFamilyCode: '',
  hireDate: today, contractStartDate: '', contractEndDate: '', employmentTypeCode: '', weeklyHours: '', weeklyMinutes: '',
  workLocationCode: '', employmentNote: '', deptId: '', jobGradeCode: '', jobTitleCode: '', rrn: '', workEmail: '',
});

/** 시간·분 입력을 분 단위 정수로. 둘 다 비면 null(미입력). */
function weeklyMinutes(h: string, m: string): number | null {
  if (!h.trim() && !m.trim()) return null;
  const hh = h.trim() ? Number(h) : 0, mm = m.trim() ? Number(m) : 0;
  if (!Number.isInteger(hh) || !Number.isInteger(mm) || mm < 0 || mm > 59) return NaN;
  return hh * 60 + mm;
}

function EmployeeCreateForm({ api, viewer, names, depts, today, onCreated, onCancel }: {
  api: EmployeeApi; viewer: Viewer; names: Names; depts: FlatDept[]; today: string; onCreated: (v: EmployeeView) => void; onCancel: () => void;
}) {
  const [d, setD] = useState<Draft>(() => emptyDraft(today));
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const set = <K extends keyof Draft>(k: K) => (v: Draft[K]) => setD((cur) => ({ ...cur, [k]: v }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const minutes = weeklyMinutes(d.weeklyHours, d.weeklyMinutes);
    if (Number.isNaN(minutes)) { setError('1주 소정근로시간은 시간·분(0~59)을 숫자로 써 주세요'); return; }
    const input: EmployeeCreate = {
      siteCode: d.siteCode.trim().toUpperCase(), name: d.name, gender: d.gender, birthDate: d.birthDate, address: d.address,
      careerHistory: d.careerHistory || null, jobDescription: d.jobDescription, jobFamilyCode: d.jobFamilyCode || null,
      hireDate: d.hireDate, renewalDate: null, contractStartDate: d.contractStartDate || null, contractEndDate: d.contractEndDate || null,
      employmentTypeCode: d.employmentTypeCode, weeklyContractMinutes: minutes, workLocationCode: d.workLocationCode || null,
      employmentNote: d.employmentNote || null, otherNote: null, deptId: d.deptId ? Number(d.deptId) : null,
      jobGradeCode: d.jobGradeCode || null, jobTitleCode: d.jobTitleCode || null, rrn: d.rrn.trim() || null,
      workEmail: d.workEmail.trim() || null,
    };
    const err = validateEmployee(input);
    if (err) { setError(err); return; }
    if (minutes !== null && minutes > MINUTES_PER_WEEK) { setError('1주 소정근로시간(분)이 너무 커요'); return; }
    setSaving(true);
    setError(null);
    try {
      const v = await api.create(input, viewer);
      setD((cur) => ({ ...cur, rrn: '' }));   // 원문을 화면 상태에 남기지 않는다
      onCreated(v);
    } catch (e2) {
      setError(errText(e2, '등록하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  /** picker: 날짜 칸이면 DateField(#261) */
  const text = (label: string, k: keyof Draft, opts: { max?: number; type?: string; placeholder?: string; picker?: boolean } = {}) => (
    <label className="field">
      <span className="field__label">{label}</span>
      {opts.picker
        ? <DateField value={String(d[k])} onChange={(v) => set(k)(v as never)} />
        : <input className="input" type={opts.type ?? 'text'} value={d[k]} maxLength={opts.max} placeholder={opts.placeholder} autoComplete="off" onChange={(e) => set(k)(e.target.value as never)} />}
    </label>
  );
  const pick = (label: string, k: keyof Draft, options: Array<{ value: string; label: string }>, emptyLabel = '선택 안 함') => (
    <label className="field">
      <span className="field__label">{label}</span>
      <select className="input" value={d[k]} onChange={(e) => set(k)(e.target.value as never)}>
        <option value="">{emptyLabel}</option>
        {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
      </select>
    </label>
  );
  const codeOpts = (c: Names[keyof Names]) => c.codes.map((x) => ({ value: x.code, label: x.name }));

  return (
    <form className="form emp-form" onSubmit={submit}>
      <p className="muted sm">사번은 저장할 때 사업장·입사연도 순번으로 자동으로 매겨져요. 소속·직급·직책은 입사 때 값이고, 이후에는 인사발령으로 바꿔요.</p>
      <div className="form__row">
        {text('성명', 'name', { max: 100 })}
        {pick('성별', 'gender', [{ value: 'M', label: '남' }, { value: 'F', label: '여' }], '선택')}
      </div>
      <div className="form__row">
        {text('생년월일', 'birthDate', { picker: true })}
        {text('주민등록번호 (선택)', 'rrn', { max: 14, type: 'password', placeholder: '000000-0000000' })}
      </div>
      {text('주소', 'address', { max: 300 })}
      {text('회사 이메일 (선택, 회사 계정 로그인에 써요)', 'workEmail', { max: 254, type: 'email', placeholder: 'name@company.example' })}
      <div className="form__row">
        {text('사업장코드', 'siteCode', { max: 3, placeholder: 'S01' })}
        {text('입사일', 'hireDate', { picker: true })}
      </div>
      <div className="form__row">
        {pick('부서', 'deptId', depts.map((x) => ({ value: String(x.deptId), label: x.path })))}
        {pick('고용형태', 'employmentTypeCode', codeOpts(names.type), '선택')}
      </div>
      <div className="form__row">
        {pick('직급', 'jobGradeCode', codeOpts(names.grade))}
        {pick('직책', 'jobTitleCode', codeOpts(names.title))}
      </div>
      <div className="form__row">
        {pick('직군', 'jobFamilyCode', codeOpts(names.family))}
        {pick('근무지', 'workLocationCode', codeOpts(names.location))}
      </div>
      {text('종사 업무', 'jobDescription', { max: 500 })}
      <div className="form__row">
        {text('계약 시작일', 'contractStartDate', { picker: true })}
        {text('계약 종료일', 'contractEndDate', { picker: true })}
      </div>
      <div className="form__row">
        <label className="field">
          <span className="field__label">1주 소정근로시간 (시간)</span>
          <input className="input" inputMode="numeric" value={d.weeklyHours} onChange={(e) => set('weeklyHours')(e.target.value.replace(/[^0-9]/g, ''))} />
        </label>
        <label className="field">
          <span className="field__label">(분)</span>
          <input className="input" inputMode="numeric" value={d.weeklyMinutes} maxLength={2} onChange={(e) => set('weeklyMinutes')(e.target.value.replace(/[^0-9]/g, ''))} />
        </label>
      </div>
      <label className="field">
        <span className="field__label">이력 (선택)</span>
        <textarea className="input" rows={2} value={d.careerHistory} maxLength={4000} onChange={(e) => set('careerHistory')(e.target.value)} />
      </label>
      <label className="field">
        <span className="field__label">고용 관련 메모 (선택)</span>
        <textarea className="input" rows={2} value={d.employmentNote} maxLength={1000} onChange={(e) => set('employmentNote')(e.target.value)} />
      </label>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <div className="form__actions">
        <button type="button" className="btn btn--ghost" onClick={onCancel}>취소</button>
        <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '등록 중…' : '등록'}</button>
      </div>
    </form>
  );
}
