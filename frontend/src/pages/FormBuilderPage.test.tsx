// 전자결재 > 신청서 양식 관리·신청서 (#218)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockCodeApi } from '../api/codes';
import { collectValues, CONDOLENCE_FIELDS, createMockFormApi, MOCK_PAY_ITEMS, payrollLinkWarning, visibleFields, type FormField } from '../api/forms';
import { createMockOrgApi } from '../api/org';
import { createMockApis } from '../api/overtime';
import { createMockTargetRuleApi } from '../api/targetRules';
import { canManageForms, navGroupsFor } from '../nav';
import { checkFields, FormBuilder } from './FormBuilderPage';
import { FormRequests } from './FormRequestsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TODAY = '2026-12-07';
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function setValue(el: HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

describe('신청서 메뉴·권한', () => {
  it('양식 관리는 CODE_WRITE(서버 /api/forms 와 같은 권한), 신청서는 모든 사원', () => {
    expect(canManageForms(['CODE_WRITE'])).toBe(true);
    expect(canManageForms(['EMP_WRITE'])).toBe(false);
    const items = (role: 'HR' | 'ADMIN' | 'EMPLOYEE', perms: string[]) =>
      navGroupsFor(role, perms).flatMap((g) => g.items.map((n) => n.id));
    // 메뉴는 공통코드 관리와 같은 규칙(인사·관리자 또는 CODE_WRITE 받은 역할), 화면은 CODE_WRITE 로 막는다
    expect(items('HR', ['CODE_WRITE'])).toContain('forms');
    expect(items('EMPLOYEE', ['CODE_WRITE'])).toContain('forms');
    expect(items('EMPLOYEE', [])).toContain('formRequests');
    expect(items('EMPLOYEE', [])).not.toContain('forms');
  });
});

describe('칸 조건·검증(서버 FormSchema 와 같은 규칙)', () => {
  it('경조사 신청: 사망일 때만 고인 성명이 보이고 필수, 숨은 칸 값은 보내지 않는다', () => {
    expect(visibleFields(CONDOLENCE_FIELDS, { kind: 'MARRIAGE_SELF' }).map((v) => v.field.key)).not.toContain('deceasedName');
    const death = visibleFields(CONDOLENCE_FIELDS, { kind: 'DEATH_PARENT' }).find((v) => v.field.key === 'deceasedName');
    expect(death?.required).toBe(true);
    expect(collectValues(CONDOLENCE_FIELDS, { kind: 'DEATH_PARENT', eventDate: TODAY }).error).toBe("'고인 성명' 칸을 입력해 주세요");
    const ok = collectValues(CONDOLENCE_FIELDS, { kind: 'MARRIAGE_SELF', eventDate: TODAY, deceasedName: '숨은 값' });
    expect(ok).toEqual({ values: { kind: 'MARRIAGE_SELF', eventDate: TODAY }, error: null });
  });

  it('선택 기간은 양쪽이 모두 비었을 때만 빼고 한쪽만 입력하면 오류를 낸다', () => {
    const dateRange = { ...CONDOLENCE_FIELDS[3], required: false };
    const timeRange: FormField = { ...dateRange, key: 'time', label: '방문 시간', type: 'TIME_RANGE' };

    expect(collectValues([dateRange], { leavePeriod: { from: '', to: '' } })).toEqual({ values: {}, error: null });
    expect(collectValues([dateRange], { leavePeriod: { from: TODAY, to: '' } }).error)
      .toBe("'휴가 희망 기간' 칸의 시작과 끝을 모두 입력해 주세요");
    expect(collectValues([dateRange], { leavePeriod: { from: '', to: TODAY } }).error)
      .toBe("'휴가 희망 기간' 칸의 시작과 끝을 모두 입력해 주세요");
    expect(collectValues([timeRange], { time: { from: '09:00', to: '' } }).error)
      .toBe("'방문 시간' 칸의 시작과 끝을 모두 입력해 주세요");
    expect(collectValues([dateRange], { leavePeriod: { from: TODAY, to: TODAY } })).toEqual({
      values: { leavePeriod: { from: TODAY, to: TODAY } }, error: null,
    });
  });

  it('체크하지 않은 체크박스도 false 조건을 평가하고 제출한다', () => {
    const checkbox: FormField = { ...CONDOLENCE_FIELDS[1], key: 'agreed', label: '동의', type: 'CHECKBOX', required: false };
    const reason: FormField = {
      ...CONDOLENCE_FIELDS[2], key: 'reason', label: '미동의 사유', required: true,
      showIf: [{ field: 'agreed', op: 'IN', values: ['false'] }], requiredIf: null,
    };

    expect(visibleFields([checkbox, reason], {}).map(({ field }) => field.key)).toEqual(['agreed', 'reason']);
    expect(collectValues([checkbox, reason], {})).toEqual({
      values: { agreed: false }, error: "'미동의 사유' 칸을 입력해 주세요",
    });
    expect(collectValues([checkbox, reason], { reason: '동의하지 않음' })).toEqual({
      values: { agreed: false, reason: '동의하지 않음' }, error: null,
    });
  });

  it('게시 전 화면 검사: 빈 양식·키 형식·겹침·선택지 없음·뒤쪽 칸 조건', () => {
    const f = (p: Partial<FormField>): FormField => ({ ...CONDOLENCE_FIELDS[1], ...p });
    expect(checkFields([])).toBe('칸을 하나 이상 넣어 주세요');
    expect(checkFields([f({ key: 'Bad' })])).toContain('영문 소문자로 시작');
    expect(checkFields([f({ key: 'a' }), f({ key: 'a' })])).toContain('겹쳐요');
    expect(checkFields([f({ key: 'a', type: 'SELECT', options: null, codeGroup: null })])).toContain('선택지나 공통코드 그룹');
    expect(checkFields([f({ key: 'a', showIf: [{ field: 'b', op: 'IN', values: ['X'] }] }), f({ key: 'b' })])).toContain('앞쪽 칸만');
    expect(checkFields(CONDOLENCE_FIELDS)).toBeNull();
  });
});

describe('양식 빌더 → 사원 신청 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const button = (text: string) => {
    const b = Array.from(host.querySelectorAll('button')).find((x) => x.textContent?.trim().startsWith(text));
    if (!b) throw new Error(`단추 없음: ${text}`);
    return b;
  };
  const control = (label: string, scope: ParentNode = host) => {
    const l = Array.from(scope.querySelectorAll('label.field')).find((x) => x.querySelector('.field__label')?.textContent?.startsWith(label));
    const c = l?.querySelector('input, select, textarea') as HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement | null;
    if (!c) throw new Error(`칸 없음: ${label}`);
    return c;
  };
  const fieldList = () => host.querySelector('[data-testid="field-list"]')!;

  it.each([
    ['적용 시작일', '새 버전 게시', 'createVersion'],
    ['결재선 적용 시작일', '결재선 저장', 'createTemplate'],
  ] as const)('%s이 잘못되면 이전 날짜로 저장하지 않는다', async (label, action, method) => {
    const api = createMockFormApi({ today: TODAY });
    const save = vi.spyOn(api, method);
    await act(async () => {
      root.render(<FormBuilder api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={TODAY} />);
    });
    await flush();
    for (const value of ['2026-12-06', '2026-12-', '']) {
      act(() => setValue(control(label), value));
      await act(async () => button(action).click());
      expect(save).not.toHaveBeenCalled();
    }
    act(() => setValue(control(label), '2026-12-08'));
    await act(async () => button(action).click());
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('기본 신청(휴가 등) 결재선: 유형을 골라 결재선을 저장한다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const save = vi.spyOn(api, 'createTemplate');
    await act(async () => {
      root.render(<FormBuilder api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={TODAY} />);
    });
    await flush();
    const tabs = host.querySelector('[aria-label="신청 유형"]')!;
    expect([...tabs.querySelectorAll('button')].map((b) => b.textContent)).toEqual(['휴가', '연장·휴일근로', '근태 정정']);
    await act(async () => { [...tabs.querySelectorAll('button')].find((b) => b.textContent === '연장·휴일근로')!.click(); });
    await flush();
    const cards = [...host.querySelectorAll('h3, h2')].map((h) => h.textContent);
    expect(cards).toContain('연장·휴일근로 결재선');
    const saveButtons = [...host.querySelectorAll('button')].filter((b) => b.textContent === '결재선 저장');
    await act(async () => { saveButtons[saveButtons.length - 1].click(); });
    await flush();
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ requestType: 'OVERTIME' }));
  });

  it('관리자가 칸을 놓아 게시하고 결재선을 연결하면 사원 신청서에 나타난다', async () => {
    const api = createMockFormApi({ today: TODAY });
    await act(async () => {
      root.render(<FormBuilder api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={TODAY} />);
    });
    await flush();
    // 시드 양식은 지금 쓰는 버전의 칸을 보여 준다
    expect(fieldList().querySelectorAll('li').length).toBe(CONDOLENCE_FIELDS.length);

    await act(async () => { setValue(control('양식 키'), 'gift'); setValue(control('양식 이름'), '선물 신청'); });
    await act(async () => { button('새 양식').click(); });
    await flush();
    expect(fieldList().textContent).toContain('여기에 칸을 끌어 놓으세요');

    // 눌러서 추가 + 끌어 놓아 추가(맨 앞)
    await act(async () => { button('+ 금액(원)').click(); });
    const drop = new Event('drop', { bubbles: true, cancelable: true });
    Object.defineProperty(drop, 'dataTransfer', { value: { getData: (t: string) => (t === 'application/x-glass-field-type' ? 'DATE' : '') } });
    await act(async () => { fieldList().querySelector('li')!.dispatchEvent(drop); });
    const labels = Array.from(fieldList().querySelectorAll('li')).map((li) => li.querySelector('button')!.textContent);
    expect(labels[0]).toContain('날짜');
    expect(labels[1]).toContain('금액(원)');
    // 놓은 칸(날짜)이 골라져 있고, 칸 설정에서 이름을 바꾸면 미리보기에 바로 보인다
    const props = host.querySelector('[aria-label="칸 설정"]')!;
    await act(async () => { setValue(control('칸 이름', props), '기념일'); });
    const preview = host.querySelector('[aria-label="미리보기"]')!;
    expect(preview.textContent).toContain('기념일');
    expect(preview.textContent).toContain('금액(원)');

    await act(async () => { button('새 버전 게시').click(); });
    await flush();
    expect(host.querySelector('[role="status"]')?.textContent).toBe(`1번째 버전을 ${TODAY}부터 쓰도록 게시했어요`);

    await act(async () => { button('결재선 저장').click(); });
    await flush();
    expect(host.textContent).toContain(`${TODAY}부터 이 결재선으로 결재해요`);
    expect((await api.templates('CUSTOM:GIFT'))[0].steps).toEqual([{ approverKind: 'DEPT_HEAD', approverRef: null, skipIfSelf: true }]);

    const avail = await api.available();
    expect(avail.find((f) => f.name === '선물 신청')?.fields.map((f) => f.label)).toEqual(['기념일', '금액(원)']);
  });

  it('양식 관리 화면 저장 권한이 없으면 새 양식·설정 저장·버전 게시·결재선 저장 버튼을 숨긴다(#250)', async () => {
    const api = createMockFormApi({ today: TODAY });
    await act(async () => {
      root.render(<FormBuilder api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={TODAY} canWrite={false} />);
    });
    await flush();
    expect(fieldList().querySelectorAll('li').length).toBe(CONDOLENCE_FIELDS.length);
    for (const t of ['새 양식', '설정 저장', '새 버전 게시', '결재선 저장']) expect(() => button(t)).toThrow();
  });

  const render = async (api = createMockFormApi({ today: TODAY })) => {
    await act(async () => {
      root.render(<FormBuilder api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={TODAY} />);
    });
    await flush();
    return api;
  };
  const enableLink = () => act(async () => {
    const l = Array.from(host.querySelectorAll('label.check')).find((x) => x.textContent?.includes('급여 연계 사용'));
    (l!.querySelector('input') as HTMLInputElement).click();
  });

  it('급여 설정을 쓸 수 없으면 양식을 열어도 항목을 조회하거나 연계 설정을 표시하지 않는다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const items = vi.spyOn(api, 'payItems');
    await act(async () => {
      root.render(<FormBuilder payrollEnabled={false} api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={TODAY} />);
    });
    await flush();
    expect(host.textContent).toContain('새 버전 게시');
    expect(host.textContent).not.toContain('급여 연계');
    expect(items).not.toHaveBeenCalled();
  });

  it('급여 미구독 시 명시적으로 연계를 해제한 새 버전만 게시하고 기존 연계는 유지한다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const linked = await api.createVersion(1, {
      effectiveFrom: TODAY, fields: CONDOLENCE_FIELDS, linkType: 'PAYROLL',
      payrollLink: { direction: 'PAY', itemCode: 'SELF_EDU', itemField: null, itemMap: null, amountSource: 'FIXED',
        amountField: null, fixedAmount: 100000, formula: null, monthRule: 'NEXT_MONTH', monthField: null },
    });
    const save = vi.spyOn(api, 'createVersion');
    const items = vi.spyOn(api, 'payItems');
    const tomorrow = '2026-12-08';
    await act(async () => {
      root.render(<FormBuilder payrollEnabled={false} api={api} codeApi={createMockCodeApi()} orgApi={createMockOrgApi()} targetApi={createMockTargetRuleApi()} today={tomorrow} />);
    });
    await flush();
    expect(button('새 버전 게시').disabled).toBe(true);
    expect(host.textContent).not.toContain('급여 연계 사용');
    await act(async () => { button('새 버전 급여 연계 해제').click(); });
    expect(save).not.toHaveBeenCalled();
    expect(button('새 버전 게시').disabled).toBe(false);
    await act(async () => { button('새 버전 게시').click(); });
    expect(save).toHaveBeenCalledWith(1, { effectiveFrom: tomorrow, fields: CONDOLENCE_FIELDS, linkType: 'NONE' });
    const versions = await api.versions(1);
    expect(versions[0].linkType).toBe('NONE');
    expect(versions[1]).toEqual(linked);
    expect(items).not.toHaveBeenCalled();
  });

  it('지급 계좌 전용 양식은 필수 네 칸만 게시하고 신청 결과를 가린다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const save = vi.spyOn(api, 'createVersion');
    await render(api);
    const toggle = Array.from(host.querySelectorAll('label')).find(l => l.textContent?.includes('지급 계좌 변경 양식'));
    await act(async () => { toggle!.querySelector('button')!.click(); });
    await act(async () => { button('새 버전 게시').click(); });
    await flush();
    const [id, input] = save.mock.calls[0];
    expect(input.linkType).toBe('PAY_ACCOUNT');
    expect(input.fields.filter(f => f.required).map(f => f.key)).toEqual(['bankCode', 'accountNo', 'holderName', 'effectiveFrom']);
    const doc = await api.submit(id, { bankCode: 'TEST_BANK', accountNo: '00011112222', holderName: '가상사원', effectiveFrom: TODAY });
    expect(doc.values.accountNo).toBe('*******2222');
    expect(JSON.stringify(await api.get(doc.requestId))).not.toContain('00011112222');
  });

  it('원천징수 비율 전용 양식은 적용 시작일만 보내고 비율 칸은 서버가 붙인다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const save = vi.spyOn(api, 'createVersion');
    await render(api);
    const toggle = Array.from(host.querySelectorAll('label')).find(l => l.textContent?.includes('원천징수 비율 변경 양식'));
    await act(async () => { toggle!.querySelector('button')!.click(); });
    expect(host.textContent).toContain('같은 해에는 한 번만');
    await act(async () => { button('새 버전 게시').click(); });
    await flush();
    const [, input] = save.mock.calls[0];
    expect(input.linkType).toBe('PAY_WITHHOLDING');
    expect(input.fields.map(f => f.key)).toEqual(['effectiveFrom']);
    expect(input.payrollLink).toBeUndefined();
  });

  it('급여 연계(#298): 칸 값별 항목 매핑·고정 금액으로 PAYROLL 버전을 게시한다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const save = vi.spyOn(api, 'createVersion');
    await render(api);
    await enableLink();
    await act(async () => { setValue(control('급여항목 정하는 방법'), 'MAP'); });
    expect((control('항목을 가를 칸') as HTMLSelectElement).value).toBe('kind');
    await act(async () => { setValue(control('본인 결혼'), 'SELF_EDU'); });
    await act(async () => { setValue(control('자녀 결혼'), 'SCHOOL_AID'); });
    await act(async () => { setValue(control('금액 출처'), 'FIXED'); });
    await act(async () => { setValue(control('고정 금액'), '100000'); });
    await act(async () => { button('새 버전 게시').click(); });
    await flush();
    expect(save).toHaveBeenCalledTimes(1);
    expect(save.mock.calls[0][1]).toMatchObject({
      linkType: 'PAYROLL',
      payrollLink: { direction: 'PAY', itemCode: null, itemField: 'kind', itemMap: { MARRIAGE_SELF: 'SELF_EDU', MARRIAGE_CHILD: 'SCHOOL_AID' }, amountSource: 'FIXED', fixedAmount: 100000, monthRule: 'NEXT_MONTH' },
    });
    expect(host.textContent).toContain('급여 연계');
  });

  it('급여 계산에서 지원하지 않는 공제 연계는 선택할 수 없다', async () => {
    await render(createMockFormApi({ today: TODAY }));
    await enableLink();
    expect(host.querySelector<HTMLOptionElement>('option[value="DEDUCT"]')?.disabled).toBe(true);
    expect(MOCK_PAY_ITEMS.some((i) => i.itemKind === 'DEDUCT')).toBe(false);
  });

  it('급여 연계(#298): 비과세 항목으로 가는데 필수 결재자 확인 칸이 없으면 경고하고 게시하지 않는다', async () => {
    const api = createMockFormApi({ today: TODAY });
    const save = vi.spyOn(api, 'createVersion');
    await render(api);
    await enableLink();
    await act(async () => { setValue(host.querySelector('select[aria-label="급여항목"]') as HTMLSelectElement, 'NONTAX_SAMPLE'); });
    expect(host.querySelector('.badge--amber')?.textContent).toContain('비과세 급여항목(비과세 예시 항목)');
    await act(async () => { button('새 버전 게시').click(); });
    await flush();
    expect(save).not.toHaveBeenCalled();
    // 필수 결재자 확인 칸이 있으면 경고가 사라진다
    const check: FormField = { ...CONDOLENCE_FIELDS[1], key: 'taxFree', label: '비과세 요건 확인', type: 'APPROVER_CHECK', required: true };
    expect(payrollLinkWarning({ direction: 'PAY', itemCode: 'NONTAX_SAMPLE', itemField: null, itemMap: null, amountSource: 'FIXED', amountField: null, fixedAmount: 1, formula: null, monthRule: 'NEXT_MONTH', monthField: null },
      [...CONDOLENCE_FIELDS, check], MOCK_PAY_ITEMS)).toBeNull();
  });

  it('승인 후 취소(#298): 승인된 신청서만 사유를 적어 취소하고 상태가 바뀐다', async () => {
    const api = createMockFormApi({ today: TODAY, registerApproval: (_t, _r, onStatus) => onStatus('APPROVED', `${TODAY}T10:00:00`) });
    await api.submit(1, { kind: 'MARRIAGE_SELF', eventDate: TODAY });
    const cancel = vi.spyOn(api, 'cancelRequest');
    await render(api);
    await act(async () => { button('승인 후 취소').click(); });
    expect(button('취소 확정').disabled).toBe(true);
    await act(async () => { setValue(control('취소 사유'), '중복 신청'); });
    await act(async () => { button('취소 확정').click(); });
    await flush();
    expect(cancel).toHaveBeenCalledWith(1, expect.any(Number), '중복 신청');
    expect(host.textContent).toContain('취소 사유: 중복 신청');
    expect((await api.requests(1))[0].status).toBe('CANCELLED');
    expect(() => button('승인 후 취소')).toThrow();
  });

  it('신청서 화면 저장 권한이 없으면 신청 버튼 대신 안내를 보인다(#250)', async () => {
    const api = createMockFormApi({ today: TODAY });
    await act(async () => { root.render(<FormRequests api={api} codeApi={createMockCodeApi()} canWrite={false} />); });
    await flush();
    expect(() => button('신청')).toThrow();
    expect(host.textContent).toContain('신청 권한이 없어요');
  });

  it('경조일을 잘못 수정하면 이전 날짜로 신청되지 않고 수정 후 제출된다', async () => {
    const api = createMockFormApi({ today: TODAY });
    await act(async () => { root.render(<FormRequests api={api} codeApi={createMockCodeApi()} />); });
    await flush();
    await act(async () => { setValue(control('경조 구분'), 'MARRIAGE_SELF'); });
    await act(async () => { setValue(control('경조일'), TODAY); });
    await act(async () => { setValue(control('경조일'), '2026-02-30'); });
    await act(async () => { button('신청').click(); });
    expect(await api.mine()).toHaveLength(0);

    await act(async () => { setValue(control('경조일'), '2026-02-28'); });
    await act(async () => { button('신청').click(); });
    const [request] = await api.mine();
    expect((await api.get(request.requestId)).values.eventDate).toBe('2026-02-28');
  });

  it('사원은 칸 정의로 만든 화면에서 신청하고, 조건부 필수 칸을 안내받는다', async () => {
    const api = createMockFormApi({ today: TODAY });
    await act(async () => { root.render(<FormRequests api={api} codeApi={createMockCodeApi()} />); });
    await flush();
    expect(host.textContent).toContain('올린 신청서가 없어요');
    expect(() => control('고인 성명')).toThrow();
    // 날짜·기간 칸은 브라우저 기본 입력 대신 선택 부품(#263)
    expect(host.querySelector('input[type="date"], input[type="time"]')).toBeNull();
    expect(host.querySelectorAll('.range-field .picker').length).toBe(2);

    await act(async () => { setValue(control('경조 구분'), 'DEATH_PARENT'); });
    await act(async () => { setValue(control('경조일'), TODAY); });
    expect(control('고인 성명').getAttribute('aria-required')).toBe('true');
    await act(async () => { button('신청').click(); });
    expect(host.querySelector('[role="alert"]')?.textContent).toBe("'고인 성명' 칸을 입력해 주세요");

    await act(async () => { setValue(control('고인 성명'), '예시고인'); });
    await act(async () => { button('신청').click(); });
    await flush();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('경조사 신청을(를) 올렸어요');
    expect(host.querySelector('.emp-table')?.textContent).toContain('결재 중');
    const mine = await api.mine();
    expect((await api.get(mine[0].requestId)).values).toEqual({ kind: 'DEATH_PARENT', eventDate: TODAY, deceasedName: '예시고인' });
  });

  it('데모 신청서를 결재함에 등록하고 결재 결과를 신청 상태에 반영한다', async () => {
    const mockApprovals = createMockApis();
    const api = createMockFormApi({ today: TODAY, registerApproval: mockApprovals.registerFormRequest });

    const request = await api.submit(1, { kind: 'MARRIAGE_SELF', eventDate: TODAY });
    const mine = await mockApprovals.approvals.list('mine');
    expect(mine).toHaveLength(1);
    expect(mine[0]).toMatchObject({ requestRef: request.requestId, requestType: 'CUSTOM:CONDOLENCE', requestTypeLabel: '신청서', title: '경조사 신청' });

    await mockApprovals.approvals.approve(mine[0].approvalId, '');
    expect((await api.get(request.requestId)).status).toBe('APPROVED');
    expect((await api.mine())[0].decidedAt).not.toBeNull();
  });

  // #294: 자녀별 연 2회·100만 원 한도와 결재자 확인 칸
  const SCHOOL_FIELDS: FormField[] = [
    { key: 'child', label: '자녀 이름', type: 'TEXT', required: true, min: null, max: null, maxLength: 50, options: null, codeGroup: null, showIf: null, requiredIf: null },
    { key: 'amount', label: '신청 금액', type: 'MONEY', required: true, min: null, max: null, maxLength: null, options: null, codeGroup: null, showIf: null, requiredIf: null },
    { key: 'taxFree', label: '비과세 요건 확인', type: 'APPROVER_CHECK', required: true, min: null, max: null, maxLength: null, options: null, codeGroup: null, showIf: null, requiredIf: null },
  ];
  const schoolForm = async () => {
    const mockApprovals = createMockApis();
    const api = createMockFormApi({ today: TODAY, registerApproval: mockApprovals.registerFormRequest });
    const f = await api.create({ formKey: 'SCHOOL', name: '학자금 신청', target: null });
    await api.createVersion(f.formId, { effectiveFrom: TODAY, fields: SCHOOL_FIELDS, linkType: 'NONE' });
    await api.update(f.formId, { name: f.name, target: null, use: true, limit: { period: 'YEAR', maxCount: 2, maxAmount: 1_000_000, amountField: 'amount', perField: 'child' } });
    return { api, formId: f.formId, approvals: mockApprovals.approvals };
  };

  it('한도는 진행 중·승인 건만 세고(반려·회수 제외) 자녀별로 따로 센다, 경계값까지 허용', async () => {
    const { api, formId, approvals } = await schoolForm();
    await api.submit(formId, { child: '첫째', amount: 300_000 });
    const [rejected] = await approvals.list('mine');
    await approvals.reject(rejected.approvalId, '서류 부족');
    await api.submit(formId, { child: '첫째', amount: 300_000 });
    await api.submit(formId, { child: '첫째', amount: 700_000 });
    const usage = (await api.available()).find((f) => f.formId === formId)!.usages;
    expect(usage).toEqual([{ perValue: '첫째', count: 2, amount: 1_000_000, remainingCount: 0, remainingAmount: 0 }]);
    await expect(api.submit(formId, { child: '첫째', amount: 1 })).rejects.toThrow('2회까지');
    await expect(api.submit(formId, { child: '둘째', amount: 1_000_001 })).rejects.toThrow('1000000원까지');
    await api.submit(formId, { child: '둘째', amount: 1_000_000 });
  });

  it('신청 화면은 남은 한도를 보이고, 결재자 확인 칸은 그리지도 보내지도 않는다', async () => {
    const { api, formId } = await schoolForm();
    await api.submit(formId, { child: '첫째', amount: 400_000 });
    await act(async () => { root.render(<FormRequests api={api} codeApi={createMockCodeApi()} />); });
    await flush();
    await act(async () => { setValue(host.querySelector<HTMLSelectElement>('select[aria-label="신청서 종류"]')!, String(formId)); });
    expect(host.textContent).toContain('자녀 이름마다 연 2회·1,000,000원까지');
    expect(host.textContent).toContain('첫째 남은 1회·600,000원');
    expect(host.textContent).not.toContain('비과세 요건 확인');
    await act(async () => { setValue(control('자녀 이름'), '첫째'); });
    expect(host.textContent).toContain("'첫째' 연 2회·1,000,000원 중 남은 1회·600,000원");
    expect(visibleFields(SCHOOL_FIELDS, {}).map((v) => v.field.key)).toEqual(['child', 'amount']);
    expect(collectValues(SCHOOL_FIELDS, { child: '둘째', amount: 1 }).values).toEqual({ child: '둘째', amount: 1 });
  });

  it('신청 성공과 새로 고침 때 선택한 양식의 남은 횟수와 금액을 갱신한다', async () => {
    const { api, formId } = await schoolForm();
    await act(async () => { root.render(<FormRequests api={api} codeApi={createMockCodeApi()} />); });
    await flush();
    await act(async () => { setValue(host.querySelector<HTMLSelectElement>('select[aria-label="신청서 종류"]')!, String(formId)); });
    await act(async () => { setValue(control('자녀 이름'), '첫째'); });
    await act(async () => { setValue(control('신청 금액'), '400000'); });
    await act(async () => { button('신청').click(); });
    await flush();
    expect(host.textContent).toContain('첫째 남은 1회·600,000원');

    await api.submit(formId, { child: '첫째', amount: 600_000 });
    await act(async () => { host.querySelector<HTMLButtonElement>('button[aria-label="새로 고침"]')!.click(); });
    await flush();
    expect(host.textContent).toContain('첫째 남은 0회·0원');
  });

  it('결재자 확인 칸 기록이 신청서에 남는다', async () => {
    const { api, formId } = await schoolForm();
    const r = await api.submit(formId, { child: '첫째', amount: 1 });
    await expect(api.check(r.requestId, { child: true })).rejects.toThrow('결재자 확인 칸이 아니에요');
    const checked = await api.check(r.requestId, { taxFree: true });
    expect(checked.checks.taxFree).toMatchObject({ checked: true, empId: 1 });
  });
});
