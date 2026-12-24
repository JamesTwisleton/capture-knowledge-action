import { useEffect, useState } from 'react';
import { NoAccess, request, type Ticket } from './api';

const AGAIN_AFTER_MS = 60_000;

/**
 * The titles of open tickets. Every question reads them all from the ticket system, so this asks once for each
 * new ID in `ids`, one question at a time, and again only after a failure.
 */
export function useTickets(ids: string[]) {
  const [tickets, setTickets] = useState<Ticket[]>([]);
  const [lookedFor, setLookedFor] = useState<string[]>([]);
  const [problem, setProblem] = useState<string>();
  const [busy, setBusy] = useState(false);

  const wanted = [...new Set(ids)].filter((id) => !lookedFor.includes(id)).join('\n');
  useEffect(() => {
    if (!wanted || busy) return;
    setBusy(true);
    request<Ticket[]>('/api/work-items', undefined, 60_000).then(
      (answer) => {
        setTickets(answer);
        setLookedFor((ids) => [...ids, ...wanted.split('\n')]);
        setProblem(undefined);
        setBusy(false);
      },
      (e: Error) => {
        setProblem(
          e instanceof NoAccess ? 'Your access does not include ticket titles.' : `Its title could not be read. ${e.message}`,
        );
        setTimeout(() => setBusy(false), AGAIN_AFTER_MS);
      },
    );
  }, [wanted, busy]);

  return {
    find: (id: string) => tickets.find((ticket) => ticket.id === id),
    /** What to say when `find` has nothing. */
    missing: (id: string) => {
      if (lookedFor.includes(id)) return 'Not among the open tickets.';
      return problem ?? 'Reading its title…';
    },
  };
}

export type Tickets = ReturnType<typeof useTickets>;
