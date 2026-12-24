// 무료체험 신청 화면 (#178). 주소 /trial 로 들어오는 로그인 전 공개 화면이다. 고객사 세션·저장소를 쓰지 않는다.
import { useState, type FormEvent } from 'react';
import { ApiError } from '../api/types';
import { Working } from '../components/ui';
import {
  HEADCOUNT_BANDS, TRIAL_CONSENT, validateTrialForm, type TrialApplyResult, type TrialForm,
} from '../api/trial';

const EMPTY: TrialForm = {
  companyName: '', contactName: '', email: '', phone: '', headcountBand: '', password: '', privacyConsent: false,
};

export function TrialSignup({ apply }: { apply: (f: TrialForm) => Promise<TrialApplyResult> }) {
  const [f, setF] = useState<TrialForm>(EMPTY);
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState<TrialApplyResult | null>(null);

  const set = <K extends keyof TrialForm>(k: K, v: TrialForm[K]) => setF((p) => ({ ...p, [k]: v }));
  const text = (k: 'companyName' | 'contactName' | 'email' | 'phone') =>
    (e: { target: { value: string } }) => set(k, e.target.value);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const err = validateTrialForm(f, confirm);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    try {
      setDone(await apply({
        ...f, companyName: f.companyName.trim(), contactName: f.contactName.trim(), email: f.email.trim(),
        phone: f.phone.trim(),
      }));
    } catch (ex) {
      setError(ex instanceof ApiError ? ex.message : '신청하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  if (done) {
    return (
      <main className="ops-login glass" aria-label="무료체험 신청 완료">
        <h1>무료체험 신청을 받았어요</h1>
        {done.status === 'CREATED' ? (
          <p>체험 회사를 만들었어요. 체험은 {done.trialEndsAt?.slice(0, 10)}까지예요.</p>
        ) : (
          <p>운영자가 확인한 뒤 체험 회사를 만들어요. 승인되면 아래 정보로 로그인할 수 있어요.</p>
        )}
        <dl className="public-dl">
          <dt>회사 코드</dt><dd><strong>{done.companyCode}</strong></dd>
          <dt>회사(법인) 코드</dt><dd>{done.enterCd}</dd>
          <dt>아이디</dt><dd>{done.loginId}</dd>
          <dt>비밀번호</dt><dd>신청할 때 정한 비밀번호</dd>
        </dl>
        <p className="muted sm">회사 코드를 꼭 적어 두세요. 체험 회사에는 예시 사원·조직·출퇴근 데이터가 들어 있어요.</p>
        <div className="form__actions"><a className="btn btn--primary" href="/">로그인 화면으로</a></div>
      </main>
    );
  }

  return (
    <main className="ops-login glass">
      <h1>Glass HR 무료체험 신청</h1>
      <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="무료체험 신청">
        <label className="field">
          <span className="field__label">회사 이름</span>
          <input className="input" aria-label="회사 이름" maxLength={100} autoComplete="organization"
            value={f.companyName} onChange={text('companyName')} />
        </label>
        <label className="field">
          <span className="field__label">담당자 이름</span>
          <input className="input" aria-label="담당자 이름" maxLength={50} autoComplete="name"
            value={f.contactName} onChange={text('contactName')} />
        </label>
        <label className="field">
          <span className="field__label">이메일</span>
          <input className="input" type="email" aria-label="이메일" maxLength={254} autoComplete="email"
            value={f.email} onChange={text('email')} />
        </label>
        <label className="field">
          <span className="field__label">연락처</span>
          <input className="input" type="tel" aria-label="연락처" maxLength={20} autoComplete="tel"
            placeholder="010-0000-0000" value={f.phone} onChange={text('phone')} />
        </label>
        <label className="field">
          <span className="field__label">상시근로자 수</span>
          <select className="input" aria-label="상시근로자 수" value={f.headcountBand}
            onChange={(e) => set('headcountBand', e.target.value)}>
            <option value="">고르기</option>
            {HEADCOUNT_BANDS.map((b) => <option key={b.value} value={b.value}>{b.label}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">체험 관리자 비밀번호 (8자 이상)</span>
          <input className="input" type="password" aria-label="비밀번호" autoComplete="new-password"
            value={f.password} onChange={(e) => set('password', e.target.value)} />
        </label>
        <label className="field">
          <span className="field__label">비밀번호 확인</span>
          <input className="input" type="password" aria-label="비밀번호 확인" autoComplete="new-password"
            value={confirm} onChange={(e) => setConfirm(e.target.value)} />
        </label>

        <section className="consent" aria-label="개인정보 수집·이용 안내">
          <h2>개인정보 수집·이용 동의 (필수)</h2>
          <dl className="public-dl">
            <dt>수집 항목</dt><dd>{TRIAL_CONSENT.items}</dd>
            <dt>이용 목적</dt><dd>{TRIAL_CONSENT.purpose}</dd>
            <dt>보유 기간</dt><dd>{TRIAL_CONSENT.retention}</dd>
          </dl>
          <p className="muted sm">{TRIAL_CONSENT.refusal}</p>
          <label className="check">
            <input type="checkbox" aria-label="개인정보 수집·이용 동의" checked={f.privacyConsent}
              onChange={(e) => set('privacyConsent', e.target.checked)} /> 위 내용에 동의해요
          </label>
        </section>

        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <div className="form__actions">
          <button className="btn btn--primary" type="submit" disabled={busy}>{busy ? <Working text="신청하는 중" /> : '무료체험 신청'}</button>
        </div>
        <a className="muted sm public-link" href="/">이미 계정이 있어요 · 로그인</a>
      </form>
    </main>
  );
}
