import { type MouseEvent, useEffect, useRef, useState } from 'react';
import { ProposalCard } from '../../components/ProposalCard';
import { type Action, CANNOT_CONNECT, NoAccess, request, useMay } from '../../lib/api';
import { outcome } from './outcome';
import type { Tickets } from '../../lib/use-tickets';

/** Several are accepted in one request, and the ticket system is asked about each in turn. */
const NO_ANSWER_MS_EACH = 60_000;
/** Longer than the gap in a double tap. */
const COVER_MS = 1_000;

/**
 * The proposals nobody has answered. A card keeps its place until you leave the page, and new ones go
 * underneath: a list that moved could put another ticket's button under your finger.
 */
export function Waiting({
  waiting,
  notRead,
  newest,
  failed,
  tickets,
  refresh,
}: {
  waiting: Action[];
  /** Why `waiting` is old, if it is. */
  notRead?: string;
  newest?: Action[];
  failed?: Action[];
  tickets: Tickets;
  refresh: () => void;
}) {
  const [cards, setCards] = useState(() => [...waiting].reverse());
  const learn = (news: Action[]) =>
    setCards((cards) => cards.map((card) => news.find((action) => action.id === card.id) ?? card));

  useEffect(() => {
    learn(waiting);
    setCards((cards) => [
      ...cards,
      ...waiting.filter((action) => !cards.some((card) => card.id === action.id)).reverse(),
    ]);
  }, [waiting]);
  useEffect(() => {
    if (newest) learn(newest);
  }, [newest]);
  // An old one is not among the newest.
  useEffect(() => {
    if (failed) learn(failed);
  }, [failed]);

  const mayDecide = useMay()('POST /api/actions/accept');
  const { decide, sending, failure, dismiss, clear } = useDecision(learn, refresh);

  const stillWaits = (card: Action) => card.state === 'PENDING' && waiting.some((action) => action.id === card.id);
  const open = cards.filter((card) => stillWaits(card) && !sending.includes(card.id));
  const comments = open.filter(({ type }) => type === 'COMMENT').map(({ id }) => id);
  const acceptAll = `Accept ${comments.length} ${comments.length === 1 ? 'comment' : 'comments'}`;

  const beside = useRef<HTMLSpanElement>(null);
  const acceptThem = () => {
    beside.current?.focus({ preventScroll: true }); // The button is about to be off, and would lose the keyboard's place.
    decide('accept', comments, acceptAll);
  };

  const aloud = notRead === CANNOT_CONNECT ? undefined : 'status';
  const old = notRead && `${notRead} This is the last answer it gave.`;

  const { problem } = failure;
  const showing = !!problem && !failure.dismissed && open.some(({ id }) => problem.ids.includes(id));
  // It goes a second after it stops showing, and takes the taps until then: one meant for it must not press the
  // button that it covered.
  useEffect(() => {
    if (!problem || showing) return;
    const timer = setTimeout(clear, COVER_MS);
    return () => clearTimeout(timer);
  }, [problem, showing]);

  if (!cards.length) return <p role={aloud} className="muted">{old ?? 'Nothing is waiting.'}</p>;
  return (
    <>
      <div className="accept-all">
        {mayDecide && (
          <button className="btn good" onClick={acceptThem} disabled={!comments.length}>
            {acceptAll}
          </button>
        )}
        <span ref={beside} tabIndex={-1} role={aloud} className={`two-lines ${old ? 'problem' : 'muted'}`}>
          {old ??
            (mayDecide
              ? 'Closing a ticket is never included. Each one needs its own answer.'
              : 'You can read these. An approver can accept or reject them.')}
        </span>
      </div>

      {cards.map((card) => {
        const onItsWay = sending.includes(card.id) && card.state === 'PENDING';
        const what =
          `${card.type === 'CLOSE' ? 'close' : 'comment on'} ${card.workItemId}` +
          (card.meetingTitle ? `, from ${card.meetingTitle}` : '');
        const press = (answer: 'accept' | 'reject') => (event: MouseEvent<HTMLElement>) => {
          // The pressed button goes away, and would take the keyboard's place on the page with it.
          event.currentTarget.parentElement?.querySelector<HTMLElement>('[role=status]')?.focus({ preventScroll: true });
          decide(answer, [card.id], `${answer === 'accept' ? 'Accept' : 'Reject'}: ${what}`);
        };
        return (
          <ProposalCard key={card.id} action={card} tickets={tickets} waited>
            <div className="p-actions">
              {mayDecide && open.includes(card) && (
                <>
                  <button className="btn good" onClick={press('accept')} aria-label={`Accept: ${what}`}>
                    {card.type === 'CLOSE' ? 'Accept: close' : 'Accept: comment'}
                  </button>
                  <button className="btn danger" onClick={press('reject')} aria-label={`Reject: ${what}`}>
                    Reject
                  </button>
                </>
              )}
              <p id={`answer-${card.id}`} role="status" tabIndex={-1} className="two-lines">
                {onItsWay && 'Sending your answer…'}
                {!stillWaits(card) && !onItsWay && (outcome(card) || 'This has been answered. If its result does not show here, check the ticket.')}
              </p>
            </div>
          </ProposalCard>
        );
      })}

      <div role="alert" className="over-the-page" style={{ opacity: showing ? 1 : 0 }}>
        {problem && (
          <>
            {problem.text}
            <button
              className="btn"
              onClick={() => {
                // Back to what failed, because this button goes too.
                document.getElementById(`answer-${problem.ids[0]}`)?.focus({ preventScroll: true });
                dismiss();
              }}
            >
              Dismiss
            </button>
          </>
        )}
      </div>
    </>
  );
}

/** Sends answers, and keeps which are on their way and the latest that failed. */
function useDecision(learn: (news: Action[]) => void, refresh: () => void) {
  const [sending, setSending] = useState<number[]>([]);
  const [failure, setFailure] = useState<{ problem?: { ids: number[]; text: string }; dismissed?: boolean }>({});
  const dismiss = () => setFailure(({ problem }) => ({ problem, dismissed: true }));
  const clear = () => setFailure({});

  const decide = async (answer: 'accept' | 'reject', ids: number[], label: string) => {
    setSending((sending) => [...sending, ...ids]);
    dismiss();
    try {
      // A change may be answered with nothing. Then the lists say what became of it.
      learn((await request<Action[] | undefined>(`/api/actions/${answer}`, { ids }, ids.length * NO_ANSWER_MS_EACH)) ?? []);
    } catch (e) {
      const text = `“${label}” failed. ${(e as Error).message}`;
      // Refused because of who is asking, nothing was done. After anything else, nobody knows yet.
      const unsure = e instanceof NoAccess ? '' : ' If it was carried out after all, its buttons will go.';
      setFailure({ problem: { ids, text: text + unsure } });
    }
    setSending((sending) => sending.filter((id) => !ids.includes(id)));
    refresh(); // After a failure too: it may have been done.
  };
  return { decide, sending, failure, dismiss, clear };
}
