import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createMockApis, hm, minutesBetween, plannedMinutes, seoulNowLocal, toOvertimeBody, validateOvertime,
  type OvertimeInput, type OvertimeRequestView,
} from '../api/overtime';
import { navFor } from '../nav';
import { ApprovalInbox } from './ApprovalInboxPage';
import { OvertimeWorkspace } from './OvertimePage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const NOW = '2099-03-10T09:00';
const flush = () => act(async () => { for (let i = 0; i < 4; i++) await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
function choose(el: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('change', { bubbles: true }));
}
const byText = (host: ParentNode, sel: string, text: string) =>
  [...host.querySelectorAll<HTMLElement>(sel)].find((b) => b.textContent?.trim() === text)!;
const fieldOf = (form: ParentNode, label: string) =>
  byText(form, '.field__label', label).parentElement!.querySelector<HTMLInputElement & HTMLSelectElement & HTMLTextAreaElement>('input, select, textarea')!;

const base: OvertimeInput = { workKind: 'OVERTIME', startAt: '2099-03-10T19:00', endAt: '2099-03-10T22:30', breakMinutes: 30, reason: ' 마감 ' };

describe('연장·휴일근로 신청 입력 검사', () => {
  it('예정 근로분은 종료 − 시작 − 휴게이고 자정을 넘겨도 맞다', () => {
    expect(plannedMinutes(base)).toBe(180);
    expect(minutesBetween('2099-03-10T23:00', '2099-03-11T01:00')).toBe(120);
    expect(hm(180)).toBe('3시간');
    expect(hm(61)).toBe('1시간 1분');
    expect(hm(5)).toBe('5분');
  });

  it('사전 신청만 받고, 시간 순서·휴게·사유를 검사한다', () => {
    expect(validateOvertime({ ...base, startAt: '2099-03-10T09:00' }, NOW)).toBe('사전 신청만 할 수 있어요. 시작 시각을 지금 이후로 정해 주세요');
    expect(validateOvertime({ ...base, endAt: '2099-03-10T19:00' }, NOW)).toBe('종료 시각은 시작 시각 뒤여야 해요');
    expect(validateOvertime({ ...base, breakMinutes: -1 }, NOW)).toBe('휴게 시간은 0분 이상 정수로 입력해 주세요');
    expect(validateOvertime({ ...base, breakMinutes: 210 }, NOW)).toBe('휴게 시간을 뺀 근로시간이 없어요');
    expect(validateOvertime({ ...base, reason: '  ' }, NOW)).toBe('사유를 입력해 주세요');
    expect(validateOvertime({ ...base, reason: 'x'.repeat(501) }, NOW)).toBe('사유는 500자 이내로 써 주세요');
    expect(validateOvertime(base, NOW)).toBeNull();
    expect(toOvertimeBody(base).reason).toBe('마감');
  });

  it('사후 허용 법인(#372)은 기한 안의 끝난 근로를 받는다', () => {
    const post = { postAllowed: true, postDeadlineDays: 7 };
    const past = { ...base, startAt: '2099-03-09T19:00', endAt: '2099-03-09T21:00', breakMinutes: 0 };
    expect(validateOvertime(past, NOW)).toBe('사전 신청만 할 수 있어요. 시작 시각을 지금 이후로 정해 주세요');
    expect(validateOvertime(past, NOW, post)).toBeNull();
    // 경계: 3월 3일(오늘 − 7일)은 받고 3월 2일은 거부
    expect(validateOvertime({ ...past, startAt: '2099-03-03T19:00', endAt: '2099-03-03T21:00' }, NOW, post)).toBeNull();
    expect(validateOvertime({ ...past, startAt: '2099-03-02T19:00', endAt: '2099-03-02T21:00' }, NOW, post))
      .toBe('사후 신청은 근무일로부터 7일 이내(2099-03-03부터)만 할 수 있어요');
    // 끝나지 않은 근로
    expect(validateOvertime({ ...past, startAt: '2099-03-10T07:00', endAt: '2099-03-10T10:00' }, NOW, post))
      .toBe('사후 신청은 끝난 근로만 신청할 수 있어요. 종료 시각을 지금 이전으로 정해 주세요');
    // 월을 넘는 기한
    expect(validateOvertime({ ...past, startAt: '2099-02-28T19:00', endAt: '2099-02-28T21:00' }, '2099-03-01T09:00', post)).toBeNull();
  });

  it('지금 시각은 Asia/Seoul 기준이다', () => {
    expect(seoulNowLocal(new Date('2099-03-10T15:30:00Z'))).toBe('2099-03-11T00:30');
  });

  it('신청·결재함 메뉴는 모든 사원에게 보인다', () => {
    for (const role of ['EMPLOYEE', 'HR', 'ADMIN'] as const) {
      expect(navFor(role).map((n) => n.id)).toEqual(expect.arrayContaining(['overtime', 'approvals']));
    }
  });
});

describe('신청 화면과 결재함', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function fillAndSubmit() {
    const form = host.querySelector<HTMLFormElement>('form')!;
    await act(async () => {
      choose(fieldOf(form, '근로 구분'), 'HOLIDAY');
      // 시작·종료는 날짜 칸과 시각 칸으로 나뉘어 있다(#262)
      type(form.querySelector<HTMLInputElement>('input[aria-label="시작 날짜"]')!, '2099-03-15');
      type(form.querySelector<HTMLInputElement>('input[aria-label="시작 시각"]')!, '09:00');
      type(form.querySelector<HTMLInputElement>('input[aria-label="종료 날짜"]')!, '2099-03-15');
      type(form.querySelector<HTMLInputElement>('input[aria-label="종료 시각"]')!, '13:00');
      type(fieldOf(form, '사유'), '설비 점검');
    });
    await act(async () => { form.requestSubmit(); });
    await flush();
  }

  it('신청하면 내 신청 목록에 결재 중으로 보인다', async () => {
    const { overtime } = createMockApis();
    const create = vi.spyOn(overtime, 'create');
    await act(async () => { root.render(<OvertimeWorkspace api={overtime} now={() => NOW} />); });
    await flush();
    expect(host.textContent).toContain('신청한 내역이 없어요');

    await fillAndSubmit();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ workKind: 'HOLIDAY', startAt: '2099-03-15T09:00', breakMinutes: 0 }));
    expect(host.querySelector('[role="status"]')?.textContent).toContain('신청했어요');
    const row = host.querySelector('tbody tr')!;
    expect(row.textContent).toContain('휴일근로');
    expect(row.textContent).toContain('4시간');
    expect(row.textContent).toContain('결재 중');
  });

  it('사전만 법인은 사후 안내가 없고, 사후 허용 법인은 기한 안내와 사전/사후 구분을 보여 준다', async () => {
    const pre = createMockApis().overtime;
    await act(async () => { root.render(<OvertimeWorkspace api={pre} now={() => NOW} />); });
    await flush();
    expect(host.querySelector('.ot-form__note')).toBeNull();

    const { overtime } = createMockApis(undefined, { postAllowed: true, postDeadlineDays: 7 });
    const view: OvertimeRequestView = {
      requestId: 1, empId: 1, workKind: 'OVERTIME', workDate: '2099-03-09', startAt: '2099-03-09T19:00:00', endAt: '2099-03-09T21:00:00',
      breakMinutes: 0, plannedMinutes: 120, reason: '장애 대응', status: 'IN_PROGRESS', requestedAt: '2099-03-10T09:00:00', decidedAt: null,
      approvalId: 2, compMethod: 'PREMIUM', post: true, noRecord: true,
    };
    const create = vi.spyOn(overtime, 'create').mockResolvedValue(view);
    vi.spyOn(overtime, 'mine').mockResolvedValueOnce([]).mockResolvedValue([view]);
    await act(async () => { root.render(<OvertimeWorkspace api={overtime} now={() => NOW} />); });
    await flush();
    expect(host.querySelector('.ot-form__note')?.textContent).toContain('근무일로부터 7일 이내(2099-03-03부터)');
    const form = host.querySelector<HTMLFormElement>('form')!;
    await act(async () => {
      type(form.querySelector<HTMLInputElement>('input[aria-label="시작 날짜"]')!, '2099-03-09');
      type(form.querySelector<HTMLInputElement>('input[aria-label="시작 시각"]')!, '19:00');
      type(form.querySelector<HTMLInputElement>('input[aria-label="종료 날짜"]')!, '2099-03-09');
      type(form.querySelector<HTMLInputElement>('input[aria-label="종료 시각"]')!, '21:00');
      type(fieldOf(form, '사유'), '장애 대응');
    });
    await act(async () => { form.requestSubmit(); });
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ startAt: '2099-03-09T19:00', endAt: '2099-03-09T21:00' }));
    expect(host.querySelector('[role="status"]')?.textContent).toContain('사후 신청했어요');
    expect(host.querySelector('[role="status"]')?.textContent).toContain('기록 없음');
    expect(host.querySelector('tbody tr td[data-label="신청 시점"]')?.textContent).toBe('사후');
  });

  it('입력이 틀리면 서버에 보내지 않고, 서버 오류는 그대로 보인다', async () => {
    const { overtime } = createMockApis();
    const create = vi.spyOn(overtime, 'create');
    await act(async () => { root.render(<OvertimeWorkspace api={overtime} now={() => NOW} />); });
    await flush();
    await act(async () => { host.querySelector<HTMLFormElement>('form')!.requestSubmit(); });
    expect(create).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('시작·종료 시각을 입력해 주세요');

    create.mockRejectedValueOnce(new Error('같은 시간대에 결재 중이거나 승인된 신청이 있어요'));
    await fillAndSubmit();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('같은 시간대에 결재 중이거나 승인된 신청이 있어요');
  });

  async function inboxWithOneDoc(warning?: string) {
    const apis = createMockApis();
    await apis.overtime.create({ ...base, startAt: '2099-03-10T19:00' });
    if (warning) {
      const detail = apis.approvals.detail;
      vi.spyOn(apis.approvals, 'detail').mockImplementation(async (id) => {
        const doc = await detail(id);
        if (doc.requestDetail && 'workKind' in doc.requestDetail) doc.requestDetail.designatedLeaveWarning = warning;
        return doc;
      });
    }
    await act(async () => { root.render(<ApprovalInbox api={apis.approvals} />); });
    await flush();
    await act(async () => { host.querySelector<HTMLElement>('tbody tr')!.click(); });
    await flush();
    return apis;
  }
  const modal = () => document.body.querySelector<HTMLElement>('.approval-doc')!;

  it('전자결재 화면 저장 권한이 없으면 문서는 보이고 승인·반려 버튼은 숨긴다(#250)', async () => {
    const apis = createMockApis();
    await apis.overtime.create({ ...base, startAt: '2099-03-10T19:00' });
    await act(async () => { root.render(<ApprovalInbox api={apis.approvals} canWrite={false} />); });
    await flush();
    await act(async () => { host.querySelector<HTMLElement>('tbody tr')!.click(); });
    await flush();
    expect(modal().textContent).toContain('1단계');
    expect(byText(modal(), 'button', '승인')).toBeUndefined();
    expect(byText(modal(), 'button', '반려')).toBeUndefined();
  });

  it('지정일 경고를 바로 표시하고 승인 사유가 공백이면 승인을 막는다', async () => {
    const warning = '연차 사용 시기 지정일이에요';
    await inboxWithOneDoc(warning);
    expect(modal().querySelector('[role="alert"]')?.textContent).toBe(warning);
    const comment = fieldOf(modal(), '의견 (승인·반려 시 사유 필수)');
    const approve = byText(modal(), 'button', '승인');
    await act(async () => { type(comment, '   '); });
    expect(approve.matches(':disabled')).toBe(true);
    await act(async () => { type(comment, '긴급 복구 작업'); });
    expect(approve.matches(':disabled')).toBe(false);
    expect(modal().textContent).toContain(warning);
  });

  it('결재할 문서를 열어 승인하면 단계와 이력이 바뀌고 신청이 승인된다', async () => {
    const apis = await inboxWithOneDoc();
    expect(modal().textContent).toContain('1단계');
    expect(modal().textContent).toContain('신청 내용');
    expect(modal().textContent).toContain('마감');
    expect(modal().textContent).toContain('휴게 시간');
    await act(async () => { byText(modal(), 'button', '승인').click(); });
    await flush();
    expect(modal().textContent).toContain('승인');
    expect(byText(modal(), 'button', '승인')).toBeUndefined();
    expect((await apis.overtime.mine())[0].status).toBe('APPROVED');
    expect(await apis.approvals.list('inbox')).toHaveLength(0);
  });

  it('전자결재 화면은 Spring 에 없는 옛 결재 종류(지출·출장·채용·교육)를 준비 중으로만 알리고, 승인하면 onChanged 를 부른다(#79)', async () => {
    const apis = createMockApis();
    await apis.overtime.create({ ...base, startAt: '2099-03-10T19:00' });
    const onChanged = vi.fn();
    await act(async () => { root.render(<ApprovalInbox api={apis.approvals} onChanged={onChanged} />); });
    await flush();
    expect(host.querySelector('[role="note"]')?.textContent).toBe('지출·출장·채용·교육 결재는 준비 중이에요');
    expect(host.querySelector('h1, h2')?.textContent).toContain('전자결재');
    await act(async () => { host.querySelector<HTMLElement>('tbody tr')!.click(); });
    await flush();
    await act(async () => { byText(modal(), 'button', '승인').click(); });
    await flush();
    expect(onChanged).toHaveBeenCalled();
  });

  it('반려는 사유가 있어야 하고, 한도 초과 같은 승인 오류는 문서 창에 보인다', async () => {
    const apis = await inboxWithOneDoc();
    const reject = vi.spyOn(apis.approvals, 'reject');
    await act(async () => { byText(modal(), 'button', '반려').click(); });
    expect(reject).not.toHaveBeenCalled();
    expect(modal().querySelector('[role="alert"]')?.textContent).toBe('반려 사유를 입력해 주세요');

    vi.spyOn(apis.approvals, 'approve').mockRejectedValueOnce(
      new Error('승인하면 2099-03-09 주의 연장근로가 12시간 1분로 1주 한도 12시간를 넘어요(근로기준법 제53조 제1항, 휴일근로 포함)'));
    await act(async () => { byText(modal(), 'button', '승인').click(); });
    await flush();
    expect(modal().querySelector('[role="alert"]')?.textContent).toContain('제53조 제1항');
    expect((await apis.overtime.mine())[0].status).toBe('IN_PROGRESS');

    await act(async () => { type(fieldOf(modal(), '의견 (반려 시 필수)'), '일정 조정'); });
    await act(async () => { byText(modal(), 'button', '반려').click(); });
    await flush();
    expect(reject).toHaveBeenCalledWith(expect.any(Number), '일정 조정');
    expect((await apis.overtime.mine())[0].status).toBe('REJECTED');
  });

  it('내가 올린 문서는 첫 승인 전에 회수할 수 있다', async () => {
    const apis = await inboxWithOneDoc();
    await act(async () => { byText(modal(), 'button', '회수').click(); });
    await flush();
    expect((await apis.overtime.mine())[0].status).toBe('WITHDRAWN');
    expect((await apis.approvals.list('mine'))[0].status).toBe('WITHDRAWN');
  });
});
