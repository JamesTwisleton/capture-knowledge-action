import { useLayoutEffect, useState } from 'react';
import { ProposalCard } from '../../components/ProposalCard';
import { type Action, request } from '../../lib/api';
import { outcome } from './outcome';
import type { Tickets } from './use-tickets';

/** Several are accepted in one request, and the ticket system is asked about each in turn. */
const NO_ANSWER_MS_EACH = 60_000;

/**
 * The proposals nobody has answered. A card keeps its place until you leave the page, and new ones go
 * underneath: a list that moved could put another ticket's button under your finger.
 */
export function Waiting({
  waiting,
  newest,
  tickets,
  refresh,
}: {
  waiting: Action[];
  newest?: Action[];
  tickets: Tickets;
  refresh: () => void;
}) {
  const [cards, setCards] = useState<Action[]>([]);
  const learn = (news: Action[]) =>
    setCards((cards) => cards.map((card) => news.find((action) => action.id === card.id) ?? card));

  // Before the screen is painted, so that it never says "nothing" while there is something.
  useLayoutEffect(() => {
    learn(waiting);
    setCards((cards) => [
      ...cards,
      ...waiting.filter((action) => !cards.some((card) => card.id === action.id)).reverse(),
    ]);
  }, [waiting]);
  useLayoutEffect(() => {
    if (newest) learn(newest);
  }, [newest]);

  const { decide, sending, problems } = useDecision(learn, refresh);
  const stillWaits = (card: Action) => card.state === 'PENDING' && waiting.some((action) => action.id === card.id);
  const open = cards.filter(stillWaits);
  const comments = open.filter(({ id, type }) => type === 'COMMENT' && !sending.includes(id)).map(({ id }) => id);

  if (!cards.length) return <p className="muted">Nothing is waiting.</p>;
  return (
    <>
      <div className="accept-all">
        <button className="btn good" onClick={() => decide('accept', comments)} disabled={!comments.length}>
          Accept {comments.length} {comments.length === 1 ? 'comment' : 'comments'}
        </button>
        <span className="muted small">Closing a ticket is never included. Each one needs its own answer.</span>
      </div>

      {cards.map((card) => {
        const onItsWay = sending.includes(card.id) && card.state === 'PENDING';
        const what = `${card.type === 'CLOSE' ? 'close' : 'comment on'} ${card.workItemId}`;
        return (
          <ProposalCard
            key={card.id}
            action={card}
            ticket={tickets.find(card.workItemId)}
            noTicket={tickets.missing}
          >
            <div className="p-actions">
              {stillWaits(card) && !onItsWay && (
                <>
                  <button className="btn good" onClick={() => decide('accept', [card.id])}>
                    Accept: {what}
                  </button>
                  <button className="btn danger" onClick={() => decide('reject', [card.id])} aria-label={`Reject: ${what}`}>
                    Reject
                  </button>
                </>
              )}
              <p role="status">
                {onItsWay && 'Sending your answer…'}
                {!stillWaits(card) && !onItsWay && (outcome(card) || 'This has been answered already.')}
              </p>
            </div>
            {stillWaits(card) && problems[card.id] && (
              <p role="alert" className="problem">
                {problems[card.id]}
              </p>
            )}
          </ProposalCard>
        );
      })}
    </>
  );
}

/** Sends answers, and keeps which are on their way and why any could not be sent. */
function useDecision(learn: (news: Action[]) => void, refresh: () => void) {
  const [sending, setSending] = useState<number[]>([]);
  const [problems, setProblems] = useState<Record<number, string | undefined>>({});

  const decide = async (answer: 'accept' | 'reject', ids: number[]) => {
    const say = (text?: string) =>
      setProblems((problems) => ({ ...problems, ...Object.fromEntries(ids.map((id) => [id, text])) }));
    setSending((sending) => [...sending, ...ids]);
    say(undefined);
    try {
      learn(await request<Action[]>(`/api/actions/${answer}`, { ids }, ids.length * NO_ANSWER_MS_EACH));
    } catch (e) {
      say((e as Error).message);
    }
    setSending((sending) => sending.filter((id) => !ids.includes(id)));
    refresh(); // After a failure too: it may have been done.
  };
  return { decide, sending, problems };
}
