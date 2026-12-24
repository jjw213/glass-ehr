import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { LuMapPin, LuShieldAlert } from 'react-icons/lu';
import { Actions, Card, CardHead, PageHead } from '../components/ui';
import { geofenceApi, geofenceOn, validateGeofence, type GeofenceApi, type GeofenceList } from '../api/geofences';
import { canManageRecordPolicies } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 시스템관리 > 사업장 좌표·반경 (#73). 휴대폰 GPS 출퇴근의 반경 판정 기준점(사업장당 1개)과 위치정보 보관 기간.
 * 근태 실적 기준 담당자(ATTENDANCE_RECORD_POLICY_ADMIN)만. 서버가 다시 막는다(403).
 * 반경 밖 허용·정확도 기준은 정책마다 다르므로 근태 실적 기준 화면의 "휴대폰 GPS 타각 사용" 아래에서 정한다.
 */
export function WorkSiteGeofencesPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManageRecordPolicies(me.permissions)) {
    return (
      <>
        <PageHead title="사업장 좌표·반경" />
        <Card i={1}>
          <CardHead title="근태 담당자만 볼 수 있어요" sub="근태 실적 기준 관리 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <GeofenceManager api={geofenceApi} toast={toast} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

interface Form { siteCode: string; latitude: string; longitude: string; radiusM: string; validFrom: string }

export function GeofenceManager({ api, toast }: { api: GeofenceApi; toast: (text: string) => void }) {
  const [data, setData] = useState<GeofenceList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [form, setForm] = useState<Form | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [keep, setKeep] = useState<{ days: string; years: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      const d = await api.list();
      setData(d);
      setKeep({ days: String(d.retention.coordRetentionDays), years: String(d.retention.consentRetentionYears) });
      setError(null);
    } catch (e) {
      setError(errText(e, '사업장 좌표를 불러오지 못했어요'));
    }
  }, [api]);

  useEffect(() => { void load(); }, [load]);

  const edit = (siteCode: string) => {
    if (!data) return;
    const cur = geofenceOn(data.geofences, siteCode, data.today);
    setForm({ siteCode, latitude: cur ? String(cur.latitude) : '', longitude: cur ? String(cur.longitude) : '',
      radiusM: String(cur?.radiusM ?? data.defaultRadiusM), validFrom: data.today });
    setFormError(null);
  };

  const save = async (e: FormEvent) => {
    e.preventDefault();
    if (!form || !data) return;
    const req = { siteCode: form.siteCode, latitude: Number(form.latitude), longitude: Number(form.longitude),
      radiusM: Number(form.radiusM), validFrom: form.validFrom };
    const err = form.latitude.trim() === '' || form.longitude.trim() === '' ? '위도·경도를 넣어 주세요' : validateGeofence(req, data.today);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      setData(await api.save(req));
      setForm(null);
      toast('사업장 좌표·반경을 저장했어요');
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const saveKeep = async (e: FormEvent) => {
    e.preventDefault();
    if (!keep) return;
    setBusy(true);
    try {
      const d = await api.saveRetention({ coordRetentionDays: Number(keep.days), consentRetentionYears: Number(keep.years) });
      setData(d);
      toast('보관 기간을 저장했어요');
    } catch (ex) {
      setError(errText(ex, '보관 기간을 저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <PageHead title="사업장 좌표·반경" sub="휴대폰 GPS 출퇴근의 반경 판정 기준점이에요. 사업장마다 기준점 1개를 적용 시작일과 함께 둬요." />
      {error && <p className="muted sm" role="alert">{error} <button className="link" onClick={() => void load()}>다시 불러오기</button></p>}
      {data && (
        <Card i={1}>
          <CardHead title="사업장 기준점" sub={`${data.today} 기준 · 기본 반경 ${data.defaultRadiusM}m`} right={<LuMapPin className="muted" />} />
          <table className="code-table table--cards" aria-label="사업장 기준점">
            <thead><tr><th>사업장</th><th>위도</th><th>경도</th><th className="num">반경</th><th>적용</th><th /></tr></thead>
            <tbody>
              {data.sites.map((s) => {
                const cur = geofenceOn(data.geofences, s.siteCode, data.today);
                const next = data.geofences.find((g) => g.siteCode === s.siteCode && g.validFrom > data.today);
                return (
                  <tr key={s.siteCode}>
                    <td className="table__main">{s.siteName} <span className="muted sm">{s.siteCode}</span></td>
                    <td className="num" data-label="위도">{cur ? cur.latitude : '—'}</td>
                    <td className="num" data-label="경도">{cur ? cur.longitude : '—'}</td>
                    <td className="num" data-label="반경">{cur ? `${cur.radiusM}m` : '—'}</td>
                    <td className="sm" data-label="적용">{cur ? `${cur.validFrom}부터` : '미등록(반경 판정 안 함)'}{next && <> · {next.validFrom}부터 바뀜</>}</td>
                    <td className="btn-row"><button className="btn btn--ghost" onClick={() => edit(s.siteCode)}>{cur ? '변경' : '등록'}</button></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          {form && (
            <form className="form-grid" onSubmit={(e) => void save(e)} aria-label="기준점 입력">
              <p className="sm">{form.siteCode} 기준점 — 지도 앱에서 사업장 입구 좌표를 복사해 넣어 주세요.</p>
              <label className="field"><span className="field__label">위도</span>
                <input className="input" inputMode="decimal" aria-label="위도" value={form.latitude} onChange={(e) => setForm({ ...form, latitude: e.target.value })} /></label>
              <label className="field"><span className="field__label">경도</span>
                <input className="input" inputMode="decimal" aria-label="경도" value={form.longitude} onChange={(e) => setForm({ ...form, longitude: e.target.value })} /></label>
              <label className="field"><span className="field__label">반경(m, 10~10000)</span>
                <input className="input" inputMode="numeric" aria-label="반경" value={form.radiusM} onChange={(e) => setForm({ ...form, radiusM: e.target.value })} /></label>
              <label className="field"><span className="field__label">적용 시작일</span>
                <input className="input" type="date" aria-label="적용 시작일" min={data.today} value={form.validFrom} onChange={(e) => setForm({ ...form, validFrom: e.target.value })} /></label>
              {formError && <p className="sm" role="alert">{formError}</p>}
              <Actions primary={<button className="btn btn--primary" type="submit" disabled={busy}>저장</button>}>
                <button className="btn btn--ghost" type="button" onClick={() => setForm(null)}>취소</button>
              </Actions>
            </form>
          )}
        </Card>
      )}
      {data && keep && (
        <Card i={2}>
          <CardHead title="위치정보 보관 기간" sub="회사 설정값이에요. 지난 좌표 원문과 동의 이력은 매일 새벽 배치가 지워요." />
          <form className="form-grid" onSubmit={(e) => void saveKeep(e)} aria-label="보관 기간">
            <label className="field"><span className="field__label">출퇴근 좌표 원문 보관(일, 1~3650)</span>
              <input className="input" inputMode="numeric" aria-label="좌표 보관 일수" value={keep.days} onChange={(e) => setKeep({ ...keep, days: e.target.value })} /></label>
            <label className="field"><span className="field__label">동의 이력 보관(퇴직 후 년, 1~20)</span>
              <input className="input" inputMode="numeric" aria-label="동의 이력 보관 연수" value={keep.years} onChange={(e) => setKeep({ ...keep, years: e.target.value })} /></label>
            <Actions primary={<button className="btn btn--primary" type="submit" disabled={busy}>보관 기간 저장</button>} />
          </form>
          <p className="muted sm">출퇴근 기록에는 판정 결과·거리·정확도만 남고, 좌표 원문은 이 기간 뒤 지워져요.</p>
        </Card>
      )}
    </>
  );
}
