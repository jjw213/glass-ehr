import { useCallback, useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react';
import { LuArrowLeft, LuSend, LuPlus } from 'react-icons/lu';
import { Card, PageHead, Avatar, cx } from '../components/ui';
import { useData, useStore } from '../state/store';
import { useIsMobile } from '../hooks/useMediaQuery';
import { useSupportBlocked } from '../state/support';
import { canScreen } from '../nav';
import { useReadOnly } from '../state/readOnly';
import { seoulToday } from '../api/employees';
import {
  formatMessageTime, isSystemMessage, MAX_MESSAGE_LENGTH, mergeMessages, messageError, threadDept, threadTitle, type ChatMessage,
} from '../api/messages';

/** 사내 메시지(#80). 지원 전환 중에는 메신저 전체를 서버가 막으므로(#197) 부르지 않고 이유만 보인다(#199). */
export function MessagesPage() {
  const blocked = useSupportBlocked();
  if (blocked) {
    return (
      <>
        <PageHead title="메시지" />
        <Card i={1}><p className="muted" role="note">{blocked}</p></Card>
      </>
    );
  }
  return <MessagesView />;
}

/** 대화방 목록은 Spring /api/threads, 본문은 대화방을 열 때 페이지로 받는다. */
function MessagesView() {
  const { send, loadMessages, markRead, refreshThreads, toast, dept } = useStore();
  const { threads, me } = useData();
  // 보내기·읽음 표시는 메시지 화면 저장 권한(#250). 없으면 입력칸을 숨기고 읽음 처리를 부르지 않는다(서버가 다시 막는다).
  // 메시지 모듈이 읽기 전용이면(#428) 대화 조회만 하고 보내기·자동 읽음 처리를 하지 않는다(서버가 403 으로 막는다).
  const readOnly = useReadOnly();
  const canWrite = canScreen(me.screens, 'messages', 'WRITE') && !readOnly;
  const mobile = useIsMobile();
  const [selId, setSelId] = useState<number | null>(mobile ? null : threads[0]?.id ?? null);
  const [msgs, setMsgs] = useState<ChatMessage[]>([]);
  const [hasMore, setHasMore] = useState(false);
  const [text, setText] = useState('');
  const [sending, setSending] = useState(false);
  const sel = threads.find((t) => t.id === selId) ?? null;
  const endRef = useRef<HTMLDivElement>(null);
  const bodyRef = useRef<HTMLDivElement>(null);
  const selectedThreadRef = useRef(selId);
  const requestVersionRef = useRef(0);
  const msgsRef = useRef<ChatMessage[]>([]);
  const loadedThreadIdRef = useRef<number | null>(null);
  const [loadedThreadId, setLoadedThreadId] = useState<number | null>(null);
  const scrollRef = useRef<{ mode: 'bottom' | 'preserve'; height?: number; top?: number } | null>(null);
  selectedThreadRef.current = selId;
  const today = seoulToday();

  const replaceMessages = useCallback((next: ChatMessage[]) => {
    msgsRef.current = next;
    setMsgs(next);
  }, []);

  /** 최신 페이지부터 기존 마지막 메시지와 만날 때까지 받아 폴링 중 생긴 누락을 메운다. */
  const loadLatest = useCallback(async (threadId: number, reset: boolean, version: number) => {
    let page = await loadMessages(threadId);
    if (!page || selectedThreadRef.current !== threadId || requestVersionRef.current !== version) return;
    // 최초 요청이 실패했다면 다음 폴링 성공을 최초 페이지 조회처럼 반영한다.
    if (reset || loadedThreadIdRef.current !== threadId) {
      scrollRef.current = { mode: 'bottom' };
      replaceMessages(page.messages);
      setHasMore(page.hasMore);
      loadedThreadIdRef.current = threadId;
      setLoadedThreadId(threadId);
      return;
    }

    const previous = msgsRef.current;
    const lastReceivedId = previous.at(-1)?.id;
    let received = page.messages;
    while (lastReceivedId != null && page.hasMore && !received.some((message) => message.id === lastReceivedId)) {
      const beforeId = page.messages[0]?.id;
      if (beforeId == null) break;
      page = await loadMessages(threadId, beforeId);
      if (!page || selectedThreadRef.current !== threadId || requestVersionRef.current !== version) return;
      received = mergeMessages(page.messages, received);
    }
    const current = msgsRef.current;
    const currentIds = new Set(current.map((message) => message.id));
    const hasNewMessage = received.some((message) => !currentIds.has(message.id));
    if (hasNewMessage) {
      const body = bodyRef.current;
      const isNearBottom = body == null || body.scrollHeight - body.scrollTop - body.clientHeight <= 80;
      if (isNearBottom) scrollRef.current = { mode: 'bottom' };
      replaceMessages(mergeMessages(current, received));
    }
    setLoadedThreadId(threadId);
  }, [loadMessages, replaceMessages]);

  // 대화방을 바꾸면 그 방의 최신 페이지를 새로 받는다.
  useEffect(() => {
    const version = ++requestVersionRef.current;
    loadedThreadIdRef.current = null;
    replaceMessages([]); setHasMore(false); setSending(false); setText(''); setLoadedThreadId(null);
    if (selId != null) void loadLatest(selId, true, version);
  }, [selId, loadLatest, replaceMessages]);

  // 이 화면이 열려 있는 동안 새 메시지를 확인한다.
  useEffect(() => {
    const id = setInterval(() => {
      if (document.visibilityState !== 'visible') return;
      void refreshThreads();
      if (selId != null) void loadLatest(selId, false, requestVersionRef.current);
    }, 4000);
    return () => clearInterval(id);
  }, [refreshThreads, loadLatest, selId]);

  // 현재 대화방 본문 조회가 성공한 뒤에만 읽음 처리한다.
  useEffect(() => {
    if (canWrite && selId != null && loadedThreadId === selId && sel?.unread) markRead(selId);
  }, [canWrite, selId, loadedThreadId, sel?.unread, markRead]);
  useLayoutEffect(() => {
    const scroll = scrollRef.current;
    const body = bodyRef.current;
    if (!scroll || !body) return;
    if (scroll.mode === 'preserve') {
      body.scrollTop = (scroll.top ?? 0) + body.scrollHeight - (scroll.height ?? 0);
    } else {
      endRef.current?.scrollIntoView?.({ block: 'end', behavior: 'smooth' });
    }
    scrollRef.current = null;
  }, [msgs]);

  const loadOlder = async () => {
    if (selId == null || msgsRef.current.length === 0) return;
    const threadId = selId;
    const version = requestVersionRef.current;
    const scroll = { mode: 'preserve' as const, height: bodyRef.current?.scrollHeight, top: bodyRef.current?.scrollTop };
    const page = await loadMessages(threadId, msgsRef.current[0].id);
    if (!page || selectedThreadRef.current !== threadId || requestVersionRef.current !== version) return;
    scrollRef.current = scroll;
    replaceMessages(mergeMessages(page.messages, msgsRef.current));
    setHasMore(page.hasMore);
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!sel || sending) return;
    const err = messageError(text);
    if (err) { toast(err); return; }
    const threadId = sel.id;
    const version = requestVersionRef.current;
    setSending(true);
    const sent = await send(threadId, text);
    if (sent && selectedThreadRef.current === threadId && requestVersionRef.current === version) {
      scrollRef.current = { mode: 'bottom' };
      setSending(false); replaceMessages(mergeMessages(msgsRef.current, [sent])); setText('');
    } else if (selectedThreadRef.current === threadId && requestVersionRef.current === version) {
      setSending(false);
    }
  };

  return (
    <>
      <PageHead title="메시지" sub="동료와 대화하고 업무를 빠르게 처리하세요" right={<button className="glass pill" onClick={() => toast('새 대화는 준비 중이에요')}><LuPlus /> 새 대화</button>} />
      <div className="split-view split-view--chat">
        {(!mobile || !sel) && (
          <Card i={1} className="split-view__list">
            <ul className="list">
              {threads.length === 0 && <li className="list__row muted">대화가 없어요</li>}
              {threads.map((t) => (
                <li key={t.id} className={cx('list__row', t.id === selId && 'active')} onClick={() => setSelId(t.id)}>
                  <Avatar name={threadTitle(t)} dept={threadDept(t)} size={40} />
                  <div className="grow">
                    <strong>{threadTitle(t)} <span className="muted sm">· {dept(threadDept(t))?.name}</span></strong>
                    <span className="muted sm ellipsis">{t.preview}</span>
                  </div>
                  {t.lastSentAt && <span className="muted sm">{formatMessageTime(t.lastSentAt, today)}</span>}
                  {t.unread > 0 && <span className="unread" aria-label={`안 읽은 메시지 ${t.unread}개`}>{t.unread}</span>}
                </li>
              ))}
            </ul>
          </Card>
        )}
        {(!mobile || sel) && sel && (
          <Card i={2} className="split-view__detail chat">
            <div className="chat__head">
              {mobile && <button className="iconbtn glass" onClick={() => setSelId(null)} aria-label="목록"><LuArrowLeft /></button>}
              <Avatar name={threadTitle(sel)} dept={threadDept(sel)} size={36} />
              <div><strong>{threadTitle(sel)}</strong><span className="muted sm">{dept(threadDept(sel))?.name}</span></div>
            </div>
            <div className="chat__body" ref={bodyRef}>
              {hasMore && <button type="button" className="glass pill" onClick={() => void loadOlder()}>이전 메시지 보기</button>}
              {msgs.map((m) => isSystemMessage(m) ? (
                // #200 지원 전환 시스템 알림: 말풍선 대신 카드. 수정·삭제 메뉴가 없고, 이 방에서 답장하면 관리자에게 간다.
                <div key={m.id} className="system-notice" role="note">
                  <strong className="sm">시스템 · {sel.members.find((x) => x.empId === m.senderEmpId)?.name ?? '관리자'} 관리자 지원 전환</strong>
                  <p>{m.text}</p>
                  <span>{formatMessageTime(m.sentAt, today)} · 시스템 알림(수정·삭제 불가)</span>
                </div>
              ) : (
                <div key={m.id} className={cx('bubble', m.mine ? 'me' : 'them')}>
                  {!m.mine && sel.members.length > 1 && <strong className="sm">{sel.members.find((x) => x.empId === m.senderEmpId)?.name}</strong>}
                  <p>{m.text}</p>
                  <span>{formatMessageTime(m.sentAt, today)}</span>
                </div>
              ))}
              <div ref={endRef} />
            </div>
            {canWrite ? (
              <form className="chat__input" onSubmit={submit}>
                <input className="input" value={text} aria-label={`메시지(최대 ${MAX_MESSAGE_LENGTH}자)`} onChange={(e) => setText(e.target.value)} placeholder={`${threadTitle(sel)}님에게 메시지 보내기`} />
                <button className="btn btn--primary icon-only" aria-label="보내기" disabled={!text.trim() || sending}><LuSend /></button>
              </form>
            ) : <p className="muted sm" role="note">메시지를 보낼 권한이 없어요</p>}
          </Card>
        )}
      </div>
    </>
  );
}
