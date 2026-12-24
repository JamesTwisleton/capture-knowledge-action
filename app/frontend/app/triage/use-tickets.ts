import { useEffect, useState } from 'react';
import { request, type Ticket } from '../../lib/api';

/**
 * The titles of open tickets. Every question reads them all from the ticket system, so this asks only when
 * `ids` names one it has not looked for, and never on a timer.
 */
export function useTickets(ids: string[]) {
  const [tickets, setTickets] = useState<Ticket[]>([]);
  const [missing, setMissing] = useState('Reading its title…');
  const find = (id: string) => tickets.find((ticket) => ticket.id === id);

  const unknown = [...new Set(ids)].filter((id) => !find(id)).sort().join();
  useEffect(() => {
    if (!unknown) return;
    request<Ticket[]>('/api/work-items', undefined, 60_000).then(
      (answer) => {
        setTickets(answer);
        setMissing('Not among the open tickets.');
      },
      (e: Error) => setMissing(`Its title could not be read. ${e.message}`),
    );
  }, [unknown]);

  return { find, missing };
}

export type Tickets = ReturnType<typeof useTickets>;
