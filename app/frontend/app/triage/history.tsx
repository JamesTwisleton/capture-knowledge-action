import { Age } from '../../components/Age';
import { TicketTitle } from '../../components/ProposalCard';
import type { Action } from '../../lib/api';
import { outcome } from './outcome';
import type { Tickets } from '../../lib/use-tickets';

export function History({ actions, tickets }: { actions: Action[]; tickets: Tickets }) {
  const settled = actions.filter(({ state }) => state !== 'PENDING' && state !== 'FAILED');
  if (!settled.length) return <p className="muted">None.</p>;
  return (
    <ul className="history">
      {settled.map((action) => {
        const ticket = tickets.find(action.workItemId);
        return (
          <li key={action.id}>
            <strong>Ticket {action.workItemId}</strong>
            {ticket && <TicketTitle ticket={ticket} />}
            <span>{outcome(action)}</span>
            <span className="muted small">
              <Age at={action.decidedAt ?? action.createdAt} />
            </span>
          </li>
        );
      })}
    </ul>
  );
}
