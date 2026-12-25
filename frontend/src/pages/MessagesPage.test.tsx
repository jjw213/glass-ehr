import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData, ChatMessage, MessagePage, MessageThread } from '../api';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #80 메시지 화면: Spring 대화방 목록·메시지 페이지·보내기·읽음. 모두 가짜 값. */
let data: AppData;
const store = {
  send: vi.fn<(id: number, text: string) => Promise<ChatMessage | undefined>>(),
  loadMessages: vi.fn<(id: number, beforeId?: number) => Promise<MessagePage | undefined>>(),
  markRead: vi.fn<(id: number) => void>(),
  refreshThreads: vi.fn(async () => {}),
  toast: vi.fn<(t: string) => void>(),
  dept: (id: string) => (id === '3' ? { id: '3', name: '가짜팀', color: '#000', desc: '', lead: '' } : undefined),
};
vi.mock('../state/store', () => ({ useStore: () => store, useData: () => data }));
vi.mock('../hooks/useMediaQuery', () => ({ useIsMobile: () => false }));

const { MessagesPage } = await import('./MessagesPage');
const { ReadOnlyCtx } = await import('../state/readOnly');

const THREADS: MessageThread[] = [
  { id: 5, members: [{ empId: 8, name: '가짜상대', deptId: 3 }], preview: '두 번째', lastSentAt: '2099-03-02T09:01:00', unread: 1 },
  { id: 6, members: [{ empId: 9, name: '다른상대', deptId: null }], preview: '', lastSentAt: null, unread: 0 },
];
const msg = (id: number, mine: boolean, text: string): ChatMessage => ({ id, senderEmpId: mine ? 1 : 8, mine, text, sentAt: '2099-03-02T09:00:00', kind: 'USER' });

const flush = () => act(async () => { await Promise.resolve(); await Promise.resolve(); });
const deferred = <T,>() => {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
};

describe('MessagesPage', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    vi.clearAllMocks();
    data = {
      me: { loginId: 'emp1', empId: 1, name: '가짜사원', dept: '', role: 'EMPLOYEE', roles: [], permissions: [], enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001' }, companies: [],
      depts: [], dashboard: null, payslips: [], threads: THREADS,
    };
    store.loadMessages.mockResolvedValue({ messages: [msg(10, false, '첫 번째'), msg(11, false, '두 번째')], hasMore: true });
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('대화방 목록(안 읽은 수)과 첫 대화방의 메시지 페이지를 보여 주고 읽음 처리한다', async () => {
    act(() => root.render(<MessagesPage />));
    await flush();
    const text = host.textContent ?? '';
    expect(text).toContain('가짜상대');
    expect(text).toContain('가짜팀');
    expect(host.querySelector('.unread')?.textContent).toBe('1');
    expect(store.loadMessages).toHaveBeenCalledWith(5);
    expect(text).toContain('첫 번째');
    expect(text).toContain('이전 메시지 보기');
    expect(store.markRead).toHaveBeenCalledWith(5);
  });

  it('#428 메시지 모듈이 읽기 전용이면 대화는 보이고 읽음 처리·입력칸은 없다', async () => {
    act(() => root.render(
      <ReadOnlyCtx.Provider value={{ module: 'messages', until: '2099-12-31' }}><MessagesPage /></ReadOnlyCtx.Provider>,
    ));
    await flush();
    expect(host.textContent).toContain('첫 번째');
    expect(store.markRead).not.toHaveBeenCalled();
    expect(host.querySelector('form')).toBeNull();
  });

  it('#200 지원 전환 시스템 알림은 말풍선 대신 카드로 그리고, 그 방에서 보낸 답장은 그대로 보낸다', async () => {
    store.loadMessages.mockResolvedValue({
      messages: [{ ...msg(30, false, '[지원 전환 종료] 가짜상대 관리자가 내 계정 화면 보기를 마쳤어요.'), kind: 'SUPPORT_LOGIN_END' }],
      hasMore: false,
    });
    act(() => root.render(<MessagesPage />));
    await flush();
    const card = host.querySelector('.system-notice');
    expect(card?.textContent).toContain('시스템 · 가짜상대 관리자 지원 전환');
    expect(card?.textContent).toContain('수정·삭제 불가');
    expect(host.querySelectorAll('.bubble')).toHaveLength(0);
    expect(card?.querySelector('button')).toBeNull();
  });

  it('이전 메시지는 첫 메시지 id 를 beforeId 로 받는다', async () => {
    act(() => root.render(<MessagesPage />));
    await flush();
    store.loadMessages.mockResolvedValueOnce({ messages: [msg(3, true, '옛날 메시지')], hasMore: false });
    const older = [...host.querySelectorAll('button')].find((b) => b.textContent === '이전 메시지 보기')!;
    act(() => older.click());
    await flush();
    expect(store.loadMessages).toHaveBeenLastCalledWith(5, 10);
    const bubbles = [...host.querySelectorAll('.bubble p')].map((p) => p.textContent);
    expect(bubbles).toEqual(['옛날 메시지', '첫 번째', '두 번째']);
    expect(host.textContent).not.toContain('이전 메시지 보기');
  });

  it('본문 조회가 성공한 뒤에만 읽음 처리한다', async () => {
    const page = deferred<MessagePage | undefined>();
    store.loadMessages.mockImplementationOnce(() => page.promise);
    act(() => root.render(<MessagesPage />));
    await flush();
    expect(store.markRead).not.toHaveBeenCalled();

    page.resolve({ messages: [msg(10, false, '조회 성공')], hasMore: false });
    await flush();
    expect(store.markRead).toHaveBeenCalledWith(5);
  });

  it('이전 메시지를 앞에 추가해도 현재 스크롤 위치를 보존한다', async () => {
    act(() => root.render(<MessagesPage />));
    await flush();
    const body = host.querySelector<HTMLDivElement>('.chat__body')!;
    let height = 300;
    Object.defineProperty(body, 'scrollHeight', { configurable: true, get: () => height });
    body.scrollTop = 80;
    store.loadMessages.mockImplementationOnce(async () => {
      height = 500;
      return { messages: [msg(3, true, '옛날 메시지')], hasMore: false };
    });

    const older = [...host.querySelectorAll('button')].find((b) => b.textContent === '이전 메시지 보기')!;
    act(() => older.click());
    await flush();
    expect(body.scrollTop).toBe(280);
  });

  it('공백만 있는 메시지는 보내지 않고, 보낸 메시지는 대화에 붙는다', async () => {
    act(() => root.render(<MessagesPage />));
    await flush();
    const input = host.querySelector<HTMLInputElement>('.chat__input input')!;
    const form = host.querySelector<HTMLFormElement>('.chat__input')!;
    const type = (v: string) => act(() => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, v);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });

    type('   ');
    act(() => form.requestSubmit());
    expect(store.send).not.toHaveBeenCalled();

    store.send.mockResolvedValueOnce(msg(12, true, '안녕하세요'));
    type('안녕하세요');
    act(() => form.requestSubmit());
    await flush();
    expect(store.send).toHaveBeenCalledWith(5, '안녕하세요');
    expect([...host.querySelectorAll('.bubble.me p')].map((p) => p.textContent)).toEqual(['안녕하세요']);
    expect(input.value).toBe('');
  });

  it('대화방을 바꾼 뒤 도착한 이전 대화방 응답은 무시한다', async () => {
    const first = deferred<MessagePage | undefined>();
    store.loadMessages
      .mockImplementationOnce(() => first.promise)
      .mockResolvedValueOnce({ messages: [msg(20, false, '다른 방 메시지')], hasMore: false });
    act(() => root.render(<MessagesPage />));
    act(() => host.querySelectorAll<HTMLLIElement>('.list__row')[1].click());
    await flush();
    expect(host.textContent).toContain('다른 방 메시지');

    first.resolve({ messages: [msg(10, false, '늦게 온 이전 방 메시지')], hasMore: false });
    await flush();
    expect(host.textContent).not.toContain('늦게 온 이전 방 메시지');
    expect(host.textContent).toContain('다른 방 메시지');
  });

  it('폴링 최신 페이지가 기존 메시지와 겹치지 않으면 겹치는 페이지까지 조회한다', async () => {
    vi.useFakeTimers();
    try {
      store.loadMessages.mockResolvedValueOnce({ messages: [msg(98, false, '기존'), msg(99, false, '기존 마지막')], hasMore: false });
      act(() => root.render(<MessagesPage />));
      await flush();

      const latest = Array.from({ length: 50 }, (_, i) => msg(100 + i, false, `새 메시지 ${100 + i}`));
      store.loadMessages
        .mockResolvedValueOnce({ messages: latest, hasMore: true })
        .mockResolvedValueOnce({ messages: [msg(99, false, '기존 마지막'), msg(100, false, '새 메시지 100')], hasMore: true });
      await act(async () => { vi.advanceTimersByTime(4000); await Promise.resolve(); await Promise.resolve(); });

      expect(store.loadMessages).toHaveBeenCalledWith(5, 100);
      expect(host.textContent).toContain('기존 마지막');
      expect(host.textContent).toContain('새 메시지 149');
    } finally {
      vi.useRealTimers();
    }
  });

  it('변경 없는 폴링과 과거 메시지를 읽는 중의 새 메시지는 스크롤을 내리지 않는다', async () => {
    vi.useFakeTimers();
    try {
      const scrollIntoView = vi.fn();
      Element.prototype.scrollIntoView = scrollIntoView;
      act(() => root.render(<MessagesPage />));
      await flush();
      scrollIntoView.mockClear();

      const body = host.querySelector<HTMLDivElement>('.chat__body')!;
      Object.defineProperties(body, {
        scrollHeight: { configurable: true, value: 1000 },
        clientHeight: { configurable: true, value: 300 },
      });
      body.scrollTop = 100;

      store.loadMessages.mockResolvedValueOnce({ messages: [msg(10, false, '첫 번째'), msg(11, false, '두 번째')], hasMore: true });
      await act(async () => { vi.advanceTimersByTime(4000); await Promise.resolve(); await Promise.resolve(); });
      expect(scrollIntoView).not.toHaveBeenCalled();

      store.loadMessages.mockResolvedValueOnce({ messages: [msg(10, false, '첫 번째'), msg(11, false, '두 번째'), msg(12, false, '새 메시지')], hasMore: true });
      await act(async () => { vi.advanceTimersByTime(4000); await Promise.resolve(); await Promise.resolve(); });
      expect(host.textContent).toContain('새 메시지');
      expect(scrollIntoView).not.toHaveBeenCalled();
    } finally {
      vi.useRealTimers();
    }
  });

  it('최초 조회 실패 후 폴링 성공 시 이전 페이지 상태도 복구한다', async () => {
    vi.useFakeTimers();
    try {
      store.loadMessages.mockResolvedValueOnce(undefined);
      act(() => root.render(<MessagesPage />));
      await flush();
      expect(host.textContent).not.toContain('이전 메시지 보기');

      store.loadMessages.mockResolvedValueOnce({ messages: [msg(50, false, '복구된 메시지')], hasMore: true });
      await act(async () => { vi.advanceTimersByTime(4000); await Promise.resolve(); await Promise.resolve(); });
      expect(host.textContent).toContain('복구된 메시지');
      expect(host.textContent).toContain('이전 메시지 보기');
    } finally {
      vi.useRealTimers();
    }
  });
});
